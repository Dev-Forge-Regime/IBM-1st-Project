package org.myweb.uniplace.domain.reservation.application;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true, parallel = true)
class BookingBackupRestoreMySqlTest {
    // Per-invocation containers keep both restored schemas independent.
    @Container
    private final MySQLContainer original = database();

    @Container
    private final MySQLContainer restored = database();

    private static MySQLContainer database() {
        return new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw,size=900m"));
    }

    @ParameterizedTest(name = "restore V{0} before upgrading to the current schema")
    @ValueSource(strings = {"21", "17"})
    void restoresThePreviousSchemaBeforeUpgradingBookingsAndPrivateDocuments(String version) throws Exception {
        var source = dataSource(original);
        Flyway.configure().dataSource(source).target(version).load().migrate();
        var before = new JdbcTemplate(source);
        var fixture = before.queryForMap("""
                SELECT building_id, space_id, user_id FROM space_reservations ORDER BY reservation_id LIMIT 1
                """);
        var building = fixture.get("building_id");
        var space = fixture.get("space_id");
        var owner = fixture.get("user_id");
        int reservation = 987601;
        int file = 987602;
        String requestKey = "e".repeat(32);

        before.update("""
                INSERT INTO space_reservations
                    (reservation_id, building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people, sr_st)
                VALUES (?, ?, ?, ?, '2040-02-03 10:00', '2040-02-03 12:00', 2, 'requested')
                """, reservation, building, space, owner);
        before.update("""
                INSERT INTO space_reservation_requests (user_id, idempotency_key, reservation_id) VALUES (?, ?, ?)
                """, owner, requestKey, reservation);
        before.update("""
                INSERT INTO room_reservation
                    (building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st, tour_pwd)
                SELECT building_id, room_id, '2040-02-03 09:30', '2040-02-03 10:00', 'Backup visitor', ?, 'confirmed', '0231'
                FROM rooms WHERE building_id = ? ORDER BY room_id LIMIT 1
                """, "010-9990-9876", building);
        before.update("""
                INSERT INTO files (file_id, file_parent_type, file_parent_id, file_path, origin_filename,
                                   rename_filename, file_size, file_type)
                VALUES (?, 'AI_DOCUMENT', ?, 'synthetic', 'summary.xlsx', 'summary.xlsx', 5, 'xlsx')
                """, file, building);
        byte[] document = {0, 1, 2, (byte) 0xfe, (byte) 0xff};
        before.update("""
                INSERT INTO private_ai_document_files (file_id, owner_user_id, content) VALUES (?, ?, ?)
                """, file, owner, document);

        if (version.equals("21")) {
            seedV21(before, owner, file);
        }
        var history = before.queryForList("""
                SELECT version, checksum FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank
                """);
        var backup = original.execInContainer("sh", "-c", """
                MYSQL_PWD="$MYSQL_PASSWORD" mysqldump --user="$MYSQL_USER" --single-transaction \
                    --no-tablespaces --set-gtid-purged=OFF --hex-blob "$MYSQL_DATABASE"
                """);
        assertThat(backup.getExitCode()).withFailMessage(backup.getStderr()).isZero();
        assertThat(backup.getStdout()).isNotBlank();
        restored.copyFileToContainer(
            Transferable.of(backup.getStdout().getBytes(StandardCharsets.UTF_8)), "/tmp/booking-backup.sql"
        );
        var restore = restored.execInContainer("sh", "-c", """
                MYSQL_PWD="$MYSQL_PASSWORD" mysql --user="$MYSQL_USER" "$MYSQL_DATABASE" < /tmp/booking-backup.sql
                """);
        assertThat(restore.getExitCode()).withFailMessage(restore.getStderr()).isZero();

        var target = dataSource(restored);
        var latest = Flyway.configure().dataSource(target).load();
        assertThat(latest.info().current().getVersion().getVersion()).isEqualTo(version);
        latest.migrate();
        latest.validate();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        var after = new JdbcTemplate(target);
        assertThat(after.queryForList("""
                SELECT version, checksum FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank LIMIT ?
                """, history.size())).isEqualTo(history);
        assertThat(after.queryForMap("""
                SELECT b.reservation_id, b.sr_st, b.sr_no_people,
                    DATE_FORMAT(b.sr_start_at, '%Y-%m-%d %H:%i') AS starts_at
                FROM space_reservation_requests r JOIN space_reservations b USING (reservation_id)
                WHERE r.user_id = ? AND r.idempotency_key = ?
                """, owner, requestKey)).containsEntry("reservation_id", reservation)
            .containsEntry("sr_st", "requested").containsEntry("sr_no_people", 2)
            .containsEntry("starts_at", "2040-02-03 10:00");
        assertThat(after.queryForMap("""
                SELECT tour_tel, tour_contact_normalized, tour_st, tour_pwd, tour_pin_token FROM room_reservation
                WHERE tour_nm = 'Backup visitor' AND tour_start_at = '2040-02-03 09:30'
                """)).containsEntry("tour_tel", "010-9990-9876")
            .containsEntry("tour_contact_normalized", "01099909876").containsEntry("tour_st", "confirmed")
            .containsEntry("tour_pwd", "0231").containsEntry("tour_pin_token", null);
        var restoredDocument = after.queryForMap("""
                SELECT f.origin_filename, d.owner_user_id, d.content,
                    DATE_FORMAT(d.expires_at, '%Y-%m-%d %H:%i:%s.%f') AS expires_at, d.purged_at
                FROM files f JOIN private_ai_document_files d USING (file_id) WHERE f.file_id = ?
                """, file);
        assertThat(restoredDocument).containsEntry("origin_filename", "summary.xlsx")
            .containsEntry("owner_user_id", owner).containsEntry("purged_at", null)
            .containsEntry("expires_at", version.equals("21") ? "2040-02-04 15:00:00.123456" : null);
        assertThat((byte[]) restoredDocument.get("content")).isEqualTo(document);
        if (version.equals("21")) {
            verifyV21Upgrade(after, owner);
        }
        assertThatThrownBy(() -> after.update("""
                INSERT INTO space_reservations (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people)
                VALUES (?, ?, ?, '2040-02-03 10:00', '2040-02-03 12:00', 1)
                """, building, space, owner)).isInstanceOf(DuplicateKeyException.class);
    }

    private static void seedV21(JdbcTemplate db, Object owner, int file) {
        db.update("""
                UPDATE private_ai_document_files SET expires_at='2040-02-04 15:00:00.123456' WHERE file_id=?
                """, file);
        db.update("""
                INSERT INTO tour_reservation_requests(idempotency_key, tour_id)
                SELECT ?, tour_id FROM room_reservation WHERE tour_nm='Backup visitor'
                """, "b".repeat(32));
        db.update("""
                INSERT INTO tour_credential_attempts(phone_key, attempts, expires_at)
                VALUES (UNHEX(SHA2('fixture',256)), 2, '2040-02-03 09:00:00.123456')
                """);
        db.update("INSERT INTO tour_contact_booking_locks(contact_key) VALUES (UNHEX(SHA2('fixture',256)))");
        db.update("""
                INSERT INTO payment(payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                          captured_price, provider, merchant_uid, payment_st, paid_at)
                VALUES (987603, ?, 1, 'order', 1, 10000, 10000, 'fixture', 'v21-receipt', 'paid', '2039-12-01')
                """, owner);
        db.update("""
                INSERT INTO payment_refund(refund_id, payment_id, refund_price, refund_st, completed_at)
                VALUES (987604, 987603, 3000, 'done', '2039-12-02')
                """);
    }

    private static void verifyV21Upgrade(JdbcTemplate db, Object owner) {
        assertThat(db.queryForObject("""
                SELECT attempts FROM tour_credential_attempts WHERE phone_key=UNHEX(SHA2('fixture',256))
                    AND expires_at='2040-02-03 09:00:00.123456'
                """, Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM tour_contact_booking_locks WHERE contact_key=UNHEX(SHA2('fixture',256))
                """, Integer.class)).isOne();

        // A restored database still needs the opt-in PIN conversion after all readers are compatible.
        var keys = new TourPinProtection("restore:" + Base64.getEncoder().encodeToString(new byte[32]), "restore");
        var job = new TourPinBackfill(db, keys, true);
        job.run(null);
        int legacy = db.queryForObject("SELECT COUNT(*) FROM room_reservation WHERE tour_pwd IS NOT NULL", Integer.class);
        for (int offset = 0; offset < legacy; offset += 100) {
            job.migrateBatch();
        }
        job.run(null);
        job.migrateBatch();
        assertThat(db.queryForObject("""
                SELECT r.tour_pin_token FROM tour_reservation_requests k JOIN room_reservation r USING (tour_id)
                WHERE k.idempotency_key=? AND r.tour_contact_normalized='01099909876'
                    AND r.tour_st='confirmed' AND r.tour_pwd IS NULL
                """, String.class, "b".repeat(32))).isEqualTo(keys.newToken("01099909876", "0231"));

        assertThat(db.queryForObject("""
                SELECT p.captured_price - f.refund_price FROM payment p JOIN payment_refund f USING (payment_id)
                WHERE p.payment_id=987603 AND f.refund_id=987604 AND p.user_id=? AND p.payment_st='paid'
                    AND f.refund_st='done' AND p.approval_requested_at IS NULL AND p.approval_lookup_ref IS NULL
                    AND f.request_fingerprint IS NULL AND f.gateway_confirmed_at IS NULL
                """, Integer.class, owner)).isEqualTo(7000);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM payment_refund_item WHERE refund_id=987604", Integer.class))
                .isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM building_delegation", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ai_order_notification_receipt", Integer.class)).isZero();
    }

    private static DriverManagerDataSource dataSource(MySQLContainer mysql) {
        return new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
    }
}
