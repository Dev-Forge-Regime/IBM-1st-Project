package org.myweb.uniplace.domain.reservation.application;

import java.nio.charset.StandardCharsets;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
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
    @Container
    private static final MySQLContainer SOURCE = new MySQLContainer("mysql:8.4");

    @Container
    private static final MySQLContainer RESTORED = new MySQLContainer("mysql:8.4");

    @Test
    void restoresThePreviousSchemaBeforeUpgradingBookingsAndPrivateDocuments() throws Exception {
        var source = dataSource(SOURCE);
        Flyway.configure().dataSource(source).target("17").load().migrate();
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

        var backup = SOURCE.execInContainer("sh", "-c", """
                MYSQL_PWD="$MYSQL_PASSWORD" mysqldump --user="$MYSQL_USER" --single-transaction \
                    --no-tablespaces --set-gtid-purged=OFF --hex-blob "$MYSQL_DATABASE"
                """);
        assertThat(backup.getExitCode()).withFailMessage(backup.getStderr()).isZero();
        assertThat(backup.getStdout()).isNotBlank();
        RESTORED.copyFileToContainer(
            Transferable.of(backup.getStdout().getBytes(StandardCharsets.UTF_8)), "/tmp/booking-backup.sql"
        );
        var restore = RESTORED.execInContainer("sh", "-c", """
                MYSQL_PWD="$MYSQL_PASSWORD" mysql --user="$MYSQL_USER" "$MYSQL_DATABASE" < /tmp/booking-backup.sql
                """);
        assertThat(restore.getExitCode()).withFailMessage(restore.getStderr()).isZero();

        var target = dataSource(RESTORED);
        var latest = Flyway.configure().dataSource(target).load();
        assertThat(latest.info().current().getVersion().getVersion()).isEqualTo("17");
        latest.migrate();
        latest.validate();
        var after = new JdbcTemplate(target);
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
                SELECT f.origin_filename, d.owner_user_id, d.content, d.expires_at, d.purged_at
                FROM files f JOIN private_ai_document_files d USING (file_id) WHERE f.file_id = ?
                """, file);
        assertThat(restoredDocument).containsEntry("origin_filename", "summary.xlsx")
            .containsEntry("owner_user_id", owner).containsEntry("expires_at", null).containsEntry("purged_at", null);
        assertThat((byte[]) restoredDocument.get("content")).isEqualTo(document);
        assertThatThrownBy(() -> after.update("""
                INSERT INTO space_reservations (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people)
                VALUES (?, ?, ?, '2040-02-03 10:00', '2040-02-03 12:00', 1)
                """, building, space, owner)).isInstanceOf(DuplicateKeyException.class);
    }

    private static DriverManagerDataSource dataSource(MySQLContainer mysql) {
        return new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
    }
}
