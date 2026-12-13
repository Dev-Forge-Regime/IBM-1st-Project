package org.myweb.uniplace.domain.payment.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

@Testcontainers(disabledWithoutDocker = true, parallel = true)
class PaymentRecoveryMySqlTest {
    @Container static final MySQLContainer ORIGINAL = mysql();
    @Container static final MySQLContainer CANDIDATE = mysql();
    @Container static final MySQLContainer RECOVERED = mysql();

    private static MySQLContainer mysql() {
        return new MySQLContainer("mysql:8.4").withStartupTimeout(Duration.ofMinutes(3));
    }

    private static final List<String> LEGACY = List.of("payment", "payment_attempt", "payment_intent",
        "monthly_charge", "payment_refund", "orders", "order_items", "complain", "notification");
    private static final List<String> ADDED = List.of("payment_refund_item", "complaint_notification_queue");
    private static Map<String, List<Map<String, Object>>> upgraded;
    private static JdbcTemplate original;
    private static JdbcTemplate candidate;
    private static JdbcTemplate recovered;

    @BeforeAll
    static void migrateThenRecoverFromANewerBackup() throws Exception {
        var v23 = schema(ORIGINAL, "23");
        v23.migrate();
        original = new JdbcTemplate(v23.getConfiguration().getDataSource());
        seedLegacy(original);

        restoreToEmptyDatabase(ORIGINAL, CANDIDATE);
        var next = schema(CANDIDATE, "27");
        assertThat(next.info().current().getVersion().toString()).isEqualTo("23");
        assertThat(next.migrate().migrationsExecuted).isEqualTo(4);
        next.validate();
        candidate = new JdbcTemplate(next.getConfiguration().getDataSource());
        upgraded = snapshot(candidate);

        // Transactions accepted after cutover cannot be recovered from the old V23 dump.
        seedAfterCutover(candidate);
        restoreToEmptyDatabase(CANDIDATE, RECOVERED);
        var current = schema(RECOVERED, "27");
        assertThat(current.info().current().getVersion().toString()).isEqualTo("27");
        current.validate();
        assertThat(current.migrate().migrationsExecuted).isZero();
        recovered = new JdbcTemplate(current.getConfiguration().getDataSource());
    }

    @Test
    void upgradingPreservesEveryLegacyRowWithoutInventingGatewayHistoryOrReplayingOldAlerts() {
        for (String table : LEGACY) {
            var rows = upgraded.get(table);
            // Compare the actual V23 shape, including nulls, before any post-cutover writes.
            var before = rows(original, table);
            assertThat(rows).as(table).hasSameSizeAs(before);
            for (int i = 0; i < rows.size(); i++) {
                assertThat(rows.get(i)).as("%s row %s", table, i).containsAllEntriesOf(before.get(i));
            }
        }
        assertThat(upgraded.get("payment")).allSatisfy(row ->
            assertThat(row).containsEntry("approval_requested_at", null).containsEntry("approval_lookup_ref", null));
        assertThat(upgraded.get("payment_refund")).allSatisfy(row ->
            assertThat(row).containsEntry("request_fingerprint", null).containsEntry("gateway_confirmed_at", null));
        for (String table : ADDED) assertThat(upgraded.get(table)).as(table).isEmpty();
    }

    @Test
    void currentBackupPreservesUnfinishedApprovalsRefundQuantitiesAndDeliveryLeases() {
        assertThat(snapshot(recovered)).isEqualTo(snapshot(candidate));
        assertThat(recovered.queryForObject("""
            SELECT DATE_FORMAT(next_attempt_at, '%Y-%m-%d %H:%i:%s.%f')
            FROM complaint_notification_queue WHERE comp_id=987402 AND attempt=3
            """, String.class)).isEqualTo("2041-02-01 15:00:00.123456");
        assertThat(recovered.queryForObject("""
            SELECT SUM(quantity) FROM payment_refund_item WHERE order_item_id=987303
            """, Integer.class)).isEqualTo(2);
    }

    @Test
    void reviewSeparatesLegacyRequestsFromUnconfirmedAndAlreadyConfirmedRefunds() throws Exception {
        var sql = Files.readString(Path.of("scripts/audit_payment_recovery.sql"));
        assertThat(recovered.queryForList(sql))
            .filteredOn(row -> (int) row.get("payment_id") >= 987100)
            .extracting(row -> row.get("payment_id"), row -> row.get("refund_id"), row -> row.get("issue"))
            .containsExactly(
                tuple(987101, null, "PENDING_WITHOUT_MARKER"),
                tuple(987102, 987202, "REFUND_WITHOUT_MARKER"),
                tuple(987103, null, "APPROVAL_UNRESOLVED"),
                tuple(987104, 987205, "REFUND_SETTLEMENT_PENDING"),
                tuple(987105, 987206, "REFUND_UNRESOLVED"),
                tuple(987106, null, "PAYMENT_DISPUTED"),
                tuple(987107, null, "READY_WITHOUT_MARKER"),
                tuple(987108, 987207, "REFUND_STATUS_UNKNOWN"));
    }

    @Test
    void detectsOrphanedAndOverRefundedItemsEvenWhenMonetaryTotalsLookValid() throws Exception {
        var sql = Files.readString(Path.of("scripts/audit_payment_recovery.sql"));
        // Keep deliberately corrupt rows private to this rollback-only connection.
        try (var connection = recovered.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                var db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                db.update("""
                    INSERT INTO payment_refund_item (refund_id,order_item_id,quantity)
                    VALUES (987201,987303,1), (987201,987304,1), (987201,987399,1)
                    """);
                assertThat(db.queryForList(sql))
                    .filteredOn(row -> row.get("order_item_id") != null)
                    .extracting(row -> row.get("refund_id"), row -> row.get("order_item_id"), row -> row.get("issue"))
                    .containsExactly(
                        tuple(987201, 987303, "REFUND_ITEM_OVER_QUANTITY"),
                        tuple(987201, 987304, "REFUND_ITEM_WRONG_ORDER"),
                        tuple(987201, 987399, "REFUND_ITEM_MISSING"),
                        tuple(987203, 987303, "REFUND_ITEM_OVER_QUANTITY"),
                        tuple(987204, 987303, "REFUND_ITEM_OVER_QUANTITY"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void detectsMissingParentsInAnIncompleteRestore() throws Exception {
        var sql = Files.readString(Path.of("scripts/audit_payment_recovery.sql"));
        try (var connection = recovered.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                var db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                // Simulate a partial import with missing parent rows only in this disposable session.
                db.execute("SET SESSION foreign_key_checks=0");
                db.update("INSERT INTO payment_refund_item VALUES (987299,987303,1)");
                db.update("""
                    INSERT INTO payment_refund (refund_id,payment_id,refund_price,refund_st)
                    VALUES (987298,987199,10,'done')
                    """);
                db.execute("SET SESSION foreign_key_checks=1");
                assertThat(db.queryForList(sql))
                    .filteredOn(row -> row.get("refund_id") instanceof Integer id && (id == 987298 || id == 987299))
                    .extracting(row -> row.get("payment_id"), row -> row.get("refund_id"), row -> row.get("issue"))
                    .containsExactlyInAnyOrder(
                        tuple(null, 987299, "REFUND_RECEIPT_MISSING"),
                        tuple(987199, 987298, "REFUND_PAYMENT_MISSING"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void oldVersionCanReadButCannotMutateTheRecoveredDatabase() throws Exception {
        // Apply the read-only policy to a separate synthetic fallback identity, never to a real DB.
        var grants = RECOVERED.execInContainer("sh", "-ec", """
            MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot <<'SQL'
            CREATE USER 'fallback'@'%' IDENTIFIED BY 'fixture-reader';
            GRANT SELECT ON test.* TO 'fallback'@'%';
            SQL
            """);
        assertThat(grants.getExitCode()).withFailMessage("%s", grants.getStderr()).isZero();
        var fallback = new DriverManagerDataSource(RECOVERED.getJdbcUrl(), "fallback", "fixture-reader");
        try (var c = fallback.getConnection(); var stmt = c.createStatement()) {
            try (var rs = stmt.executeQuery("SELECT payment_st FROM payment WHERE payment_id=987103")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("pending");
            }
            for (String sql : List.of(
                "UPDATE payment SET payment_st='paid' WHERE payment_id=987103",
                "UPDATE monthly_charge SET charge_st='unpaid' WHERE charge_id=987102",
                "INSERT INTO payment_refund (payment_id,refund_price,refund_st) VALUES (987102,10,'requested')",
                "DELETE FROM payment_refund WHERE refund_id=987205",
                "DELETE FROM complaint_notification_queue WHERE comp_id=987402")) {
                assertThatThrownBy(() -> stmt.executeUpdate(sql)).as(sql)
                    .isInstanceOfSatisfying(SQLException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(1142));
            }
        }
    }

    private static Flyway schema(MySQLContainer mysql, String version) {
        return Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
            .target(version).load();
    }

    private static void restoreToEmptyDatabase(MySQLContainer source, MySQLContainer target) throws Exception {
        var backup = source.execInContainer("sh", "-ec", """
            MYSQL_PWD="$MYSQL_PASSWORD" mysqldump --user="$MYSQL_USER" --single-transaction \
                --no-tablespaces --set-gtid-purged=OFF --hex-blob --default-character-set=utf8mb4 \
                --skip-add-drop-table "$MYSQL_DATABASE"
            """);
        assertThat(backup.getExitCode()).withFailMessage("%s", backup.getStderr()).isZero();
        assertThat(backup.getStdout()).isNotBlank();
        target.copyFileToContainer(Transferable.of(backup.getStdout().getBytes(StandardCharsets.UTF_8)), "/tmp/recovery.sql");
        var restore = target.execInContainer("sh", "-ec", """
            MYSQL_PWD="$MYSQL_PASSWORD" mysql --user="$MYSQL_USER" --default-character-set=utf8mb4 \
                "$MYSQL_DATABASE" < /tmp/recovery.sql
            """);
        assertThat(restore.getExitCode()).withFailMessage("%s", restore.getStderr()).isZero();
    }

    private static Map<String, List<Map<String, Object>>> snapshot(JdbcTemplate db) {
        var tables = new TreeMap<String, List<Map<String, Object>>>();
        for (String table : LEGACY) tables.put(table, rows(db, table));
        for (String table : ADDED) tables.put(table, rows(db, table));
        return tables;
    }

    private static List<Map<String, Object>> rows(JdbcTemplate db, String table) {
        // All tables in this allowlist start with their primary key, including the two-column item key.
        return db.queryForList("SELECT * FROM " + table + " ORDER BY 1, 2");
    }

    private static void seedLegacy(JdbcTemplate db) {
        db.update("""
            INSERT INTO payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                captured_price,provider,merchant_uid,idempotency_key,payment_st) VALUES
            (987101,'user1',1,'order',987101,100,0,'TOSS','old-1','old-key-1','pending'),
            (987102,'user1',2,'monthly_charge',987102,100,100,'KAKAO','old-2','old-key-2','paid'),
            (987104,'user1',1,'order',987104,100,100,'KAKAO','old-4','old-key-4','paid')
            """);
        db.update("INSERT INTO payment_attempt (payment_id,attempt_st) VALUES (987101,'requested')");
        db.update("""
            INSERT INTO payment_intent (payment_id,provider,intent_st,provider_ref_id,returned_params_json)
            VALUES (987101,'TOSS','RETURNED','legacy-ref',JSON_OBJECT('status','fixture'))
            """);
        db.update("""
            INSERT INTO monthly_charge (charge_id,contract_id,charge_type,billing_dt,price,charge_st,payment_id)
            VALUES (987102,1,'rent','2041-01',100,'paid',987102)
            """);
        db.update("""
            INSERT INTO orders (order_id,user_id,order_st,total_price,payment_id)
            VALUES (987101,'user1','ordered',100,987101),(987104,'user1','paid',100,987104)
            """);
        db.update("""
            INSERT INTO order_items (order_item_id,order_id,prod_id,building_id,order_quantity,order_price)
            VALUES (987303,987104,1,1,2,40),(987304,987101,2,1,1,100)
            """);
        db.update("""
            INSERT INTO payment_refund (refund_id,payment_id,refund_price,refund_st,refund_reason)
            VALUES (987201,987104,10,'done','이전 환불'), (987202,987102,30,'requested','대조 필요')
            """);
        db.update("""
            INSERT INTO complain (comp_id,user_id,comp_title,comp_ctnt,code,comp_st)
            VALUES (987401,'user1','이전 접수','기존 알림 유지','COMP_SAFETY','received')
            """);
        db.update("""
            INSERT INTO notification (receiver_id,code,target_id,target,message)
            VALUES ('jinung2','COMP_NEW',987401,'support','기존 알림')
            """);
    }

    private static void seedAfterCutover(JdbcTemplate db) {
        db.update("""
            INSERT INTO payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                captured_price,provider,merchant_uid,payment_st,approval_requested_at,approval_lookup_ref) VALUES
            (987103,'user1',1,'order',987103,100,0,'TOSS','new-3','pending','2041-02-01 00:00:00','lookup-3'),
            (987105,'user1',1,'order',987105,100,100,'KAKAO','new-5','paid',NULL,NULL),
            (987106,'user1',1,'order',987106,100,0,'KAKAO','new-6','disputed',NULL,NULL),
            (987107,'user1',1,'order',987107,100,0,'TOSS','new-7','ready',NULL,NULL),
            (987108,'user1',1,'order',987108,100,100,'TOSS','new-8','paid',NULL,NULL)
            """);
        db.update("""
            INSERT INTO payment_refund (refund_id,payment_id,refund_price,refund_st,request_fingerprint,gateway_confirmed_at)
            VALUES (987203,987104,20,'done',REPEAT('a',64),'2041-02-01 00:01:00'),
                   (987204,987104,20,'done',REPEAT('b',64),'2041-02-01 00:02:00'),
                   (987205,987104,30,'requested',REPEAT('c',64),'2041-02-01 00:03:00'),
                   (987206,987105,20,'requested',REPEAT('d',64),NULL),
                   (987207,987108,NULL,NULL,NULL,NULL)
            """);
        db.update("INSERT INTO payment_refund_item VALUES (987203,987303,1),(987204,987303,1)");
        db.update("""
            INSERT INTO complain (comp_id,user_id,comp_title,comp_ctnt,code,comp_st)
            VALUES (987402,'user1','새 신고','분류 대기','COMP_SAFETY','received')
            """);
        db.update("""
            INSERT INTO complaint_notification_queue (comp_id,next_attempt_at,attempt)
            VALUES (987402,'2041-02-01 15:00:00.123456',3)
            """);
    }
}
