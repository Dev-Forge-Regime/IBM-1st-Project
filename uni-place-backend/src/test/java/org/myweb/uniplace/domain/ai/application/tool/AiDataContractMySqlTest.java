package org.myweb.uniplace.domain.ai.application.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.api.AiToolController;
import org.myweb.uniplace.domain.ai.application.tool.AiDataContract.Audience;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.domain.enums.UserStatus;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks {@link AiDataContract} against the schema the Flyway migrations build on MySQL: every table and projection
 * the contract names can be read, and the rewritten SQL keeps personal and secret data out of reach. A migration that
 * drops or renames a column the contract reads fails here. Skipped where Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class AiDataContractMySqlTest {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
        .withDatabaseName("uniplace")
        .withUsername("uniplace")
        .withPassword("uniplace-test");

    private static final String OTHER_USER = "contract-test-other";
    private static String user;

    @Test
    void readsLowStockThroughTheInternalTokenWithTheFixedProjection() throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO building (building_id, building_nm, building_addr, delete_yn) VALUES
                    (930001, 'AAA stock fixture', 'synthetic', 'N'), (930002, 'AAA deleted fixture', 'synthetic', 'Y')
                """);
            for (int id = 930001; id <= 930003; id++) {
                statement.executeUpdate("""
                    INSERT INTO product (prod_id, prod_nm, prod_price, prod_stock, code, prod_desc)
                    SELECT %d, 'fixture product %d', 1000, 20, code, 'synthetic' FROM common_code LIMIT 1
                    """.formatted(id, id));
            }
            statement.executeUpdate("""
                INSERT INTO product_building_stock (prod_id, building_id, stock) VALUES
                    (930001, 930001, 0), (930002, 930001, 4), (930003, 930001, 5), (930001, 930002, 0)
                """);
        }
        var executor = new AiToolExecutor(null, publicReads(), null, null, null, null);
        var endpoint = new AiToolController(executor);
        var request = new ObjectMapper().convertValue(Map.of("tool", "list_low_stock_alerts"), AiToolRequest.class);
        assertThat(endpoint.execute(null, null, request).getStatusCode().value()).isEqualTo(503);
        ReflectionTestUtils.setField(endpoint, "internalToken", "synthetic-alert-token");
        assertThat(endpoint.execute(null, null, request).getStatusCode().value()).isEqualTo(401);
        assertThat(endpoint.execute("incorrect", null, request).getStatusCode().value()).isEqualTo(401);

        var response = endpoint.execute("synthetic-alert-token", null, request);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().isSuccess()).isTrue();
        assertThat(response.getBody().getData()).filteredOn(row -> ((String) row.get("building_nm")).startsWith("AAA "))
            .containsExactly(
                Map.of("building_nm", "AAA stock fixture", "prod_nm", "fixture product 930001", "stock", 0),
                Map.of("building_nm", "AAA stock fixture", "prod_nm", "fixture product 930002", "stock", 4)
            );
    }

    @Test
    void readsMonthlyChargesAndOneOrderPaymentPerTransactionInItsOriginalBuilding() throws SQLException {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        String deliveryBuilding = "Uniplace B";
        int deliveryRoom = jdbc.queryForObject("""
            SELECT r.room_id FROM rooms r JOIN building b ON r.building_id = b.building_id
            WHERE b.building_nm = ? ORDER BY r.room_id LIMIT 1
            """, Integer.class, deliveryBuilding);
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE contract SET payment_day=31 WHERE contract_id=1");
            statement.executeUpdate("""
                INSERT INTO monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
                VALUES (931001, 1, 'rent', '2031-02', 2147483648, 'paid'),
                       (931002, 1, 'manage_fee', '2031-02', 0, 'unpaid')
                """);
            statement.executeUpdate("""
                INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                     captured_price, payment_st, paid_at, created_at, provider, merchant_uid)
                VALUES (931001, 'user1', 1, 'order', 931001, 2147483648, 0, 'paid', '2031-02-01 00:00:00',
                        '2031-01-31 23:59:00', 'kakao', 'billing-report-fixture-1'),
                       (931002, 'user1', 2, 'monthly_charge', 931001, 2147483648, 2147483648, 'paid', '2031-02-01',
                        '2031-02-01', 'kakao', 'billing-report-fixture-2'),
                       (931003, 'user1', 1, 'order', 931001, 30, 30, 'paid', '2031-01-31 23:59:59',
                        '2031-01-31', 'kakao', 'billing-report-fixture-3'),
                       (931004, 'user1', 1, 'order', 931001, 40, 40, 'paid', '2031-03-01 00:00:00',
                        '2031-02-28', 'kakao', 'billing-report-fixture-4'),
                       (931005, 'user1', 1, 'order', 931005, 23, 23, 'paid', '2031-02-28 23:59:59',
                        '2031-02-28', 'kakao', 'billing-report-fixture-5')
                """);
            statement.executeUpdate("UPDATE monthly_charge SET payment_id=931002 WHERE charge_id=931001");
            statement.executeUpdate("""
                INSERT INTO orders (order_id, user_id, order_st, total_price, order_created_at)
                VALUES (931001, 'user1', 'paid', 2147483648, '2026-12-31'),
                       (931005, 'user1', 'paid', 23, '2026-12-31')
                """);
            statement.executeUpdate("""
                INSERT INTO room_service_order (order_id, parent_order_id, user_id, room_id, total_price, order_st)
                VALUES (931001, 931001, 'user1', %d, 2147483648, 'paid'),
                       (931002, 931001, 'user1', %d, 2147483648, 'paid')
                """.formatted(deliveryRoom, deliveryRoom));
        }

        var users = mock(UserRepository.class);
        var admin = User.builder().userRole(UserRole.admin).userSt(UserStatus.active).build();
        when(users.findById("billing-admin")).thenReturn(Optional.of(admin));
        when(users.findById(OTHER_USER)).thenReturn(Optional.of(User.builder()
            .userRole(UserRole.tenant).userSt(UserStatus.active).build()));
        var endpoint = new AiToolController(new AiToolExecutor(jdbc, null, null, null, users, null));
        ReflectionTestUtils.setField(endpoint, "internalToken", "billing-report-token");
        var request = billingRequest("billing-admin", Map.of("month", "2031-02"));
        assertThat(endpoint.execute(null, null, request).getStatusCode().value()).isEqualTo(401);
        var tenant = billingRequest(OTHER_USER, request.getArgs());
        assertThat(endpoint.execute("billing-report-token", null, tenant).getStatusCode().value()).isEqualTo(401);

        var result = endpoint.execute("billing-report-token", null, request).getBody();
        assertThat(result.isSuccess()).isTrue();
        @SuppressWarnings("unchecked")
        var charges = (List<Map<String, Object>>) result.getMeta().get("charges");
        @SuppressWarnings("unchecked")
        var payments = (List<Map<String, Object>>) result.getMeta().get("payments");
        assertThat(charges).extracting(row -> row.get("price")).containsExactly("2147483648", "0");
        assertThat(charges.getFirst()).containsEntry("due_date", "2031-02-28")
            .containsEntry("payment_id", 931002).doesNotContainKey("payment_day");
        assertThat(charges.getLast().get("payment_id")).isNull();
        assertThat(charges.getLast()).doesNotContainKeys("due_date", "payment_day");
        assertThat(payments).extracting(row -> row.get("payment_id")).containsExactlyInAnyOrder(931001, 931005);
        assertThat(payments).filteredOn(row -> row.get("payment_id").equals(931001)).singleElement()
            .satisfies(row -> assertThat(row).containsEntry("building_nm", deliveryBuilding)
                .containsEntry("total_price", "2147483648").containsEntry("captured_price", "0")
                .containsEntry("paid_date", "2031-02-01"));
        assertThat(payments).filteredOn(row -> row.get("payment_id").equals(931005)).singleElement()
            .satisfies(row -> assertThat(row.get("building_nm")).isEqualTo(charges.getFirst().get("building_nm")));

        var filtered = billingRequest(request.getUserId(), Map.of("month", "2031-02", "buildingName", deliveryBuilding));
        var exact = endpoint.execute("billing-report-token", null, filtered).getBody();
        assertThat(exact.getMeta()).containsEntry("charges", List.of()).containsEntry("payments",
            payments.stream().filter(row -> row.get("payment_id").equals(931001)).toList());
        var unmatched = billingRequest(request.getUserId(), Map.of("month", "2031-02", "buildingName", deliveryBuilding + "%"));
        assertThat(endpoint.execute("billing-report-token", null, unmatched).getBody().getMeta())
            .containsEntry("charges", List.of()).containsEntry("payments", List.of());
        var invalid = billingRequest(request.getUserId(), Map.of("month", "2031-13"));
        assertThat(endpoint.execute("billing-report-token", null, invalid).getBody().getError()).isEqualTo("INVALID_BILLING_MONTH");
        jdbc.update("""
            INSERT INTO monthly_charge (contract_id, charge_type, billing_dt, price)
            SELECT 1, 'rent', '2031-03', 1 FROM rooms a CROSS JOIN rooms b LIMIT 1001
            """);
        var oversized = billingRequest(request.getUserId(), Map.of("month", "2031-03"));
        assertThat(endpoint.execute("billing-report-token", null, oversized).getBody().getError()).isEqualTo("BILLING_REPORT_TOO_LARGE");
        admin.changeStatus(UserStatus.inactive);
        assertThat(endpoint.execute("billing-report-token", null, request).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void privateLookupRequiresTheVerifiedActiveAccount() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        var users = mock(UserRepository.class);
        var owner = User.builder().userId(user).userRole(UserRole.tenant).userSt(UserStatus.active).build();
        when(users.findById(user)).thenReturn(Optional.of(owner));
        var endpoint = new AiToolController(new AiToolExecutor(jdbc, null, null, null, users, null));
        var request = new ObjectMapper().convertValue(
            Map.of("tool", "query_my_data", "userId", user, "args", Map.of("sql", "SELECT user_id FROM contract")),
            AiToolRequest.class);
        String token = "synthetic-private-lookup-token";
        ReflectionTestUtils.setField(endpoint, "internalToken", token);
        var encoder = Base64.getUrlEncoder();
        var actor = encoder.encodeToString(user.getBytes(StandardCharsets.UTF_8));
        var other = encoder.encodeToString(OTHER_USER.getBytes(StandardCharsets.UTF_8));

        assertThat(endpoint.execute(token, null, request).getStatusCode().value()).isEqualTo(401);
        assertThat(endpoint.execute(token, other, request).getStatusCode().value()).isEqualTo(401);
        assertThat(endpoint.execute(null, actor, request).getStatusCode().value()).isEqualTo(401);
        var permitted = endpoint.execute(token, actor, request);
        assertThat(permitted.getStatusCode().value()).isEqualTo(200);
        assertThat(permitted.getBody().getData()).isNotEmpty().extracting(row -> row.get("user_id")).containsOnly(user);

        owner.changeStatus(UserStatus.inactive);
        assertThat(endpoint.execute(token, actor, request).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void roomServiceMatchesTheVerifiedTenantsLeaseStockAndNetPurchasedQuantities() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        jdbc.update("""
            INSERT INTO building(building_id,building_nm,building_addr) VALUES
            (932001,'Home fixture','test'),(932002,'Other fixture','test')
            """);
        jdbc.update("""
            INSERT INTO rooms(room_id, room_no, floor, room_size, building_id, rent_price) VALUES
            (932001,101,1,20,932001,100),(932002,102,1,20,932001,100),(932003,101,1,20,932002,100)
            """);
        for (int room : List.of(932001, 932002)) {
            jdbc.update("""
                INSERT INTO contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                    contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
                VALUES (?,?,'2032-02-29','2032-02-29',100,1,'active','test','000','test','test')
                """, OTHER_USER, room);
        }
        for (int i = 1; i <= 7; i++) {
            jdbc.update("""
                INSERT INTO product(prod_id,prod_nm,prod_price,prod_stock,code,prod_desc)
                SELECT ?,?,1000,40,code,'test' FROM common_code LIMIT 1
                """, 932000 + i, "fixture " + i);
            jdbc.update("INSERT INTO product_building_stock(prod_id,building_id,stock) VALUES (?,?,?)",
                932000 + i, i == 7 ? 932002 : 932001, i == 3 ? 0 : 9);
        }
        jdbc.update("UPDATE product SET prod_st='sold_out' WHERE prod_id=932004");
        jdbc.update("UPDATE product SET prod_price=0 WHERE prod_id=932005");
        jdbc.update("UPDATE product SET prod_price=2147483648 WHERE prod_id=932006");
        jdbc.update("""
            INSERT INTO payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,provider,merchant_uid,payment_st)
            VALUES (932001,?,1,'order',932001,5000,'fixture','fixture-932001','paid')
            """, OTHER_USER);
        jdbc.update("""
            INSERT INTO orders(order_id,user_id,order_st,total_price,payment_id) VALUES
            (932001,?,'paid',5000,932001),(932002,?,'cancelled',3000,null),(932003,?,'paid',9000,null)
            """, OTHER_USER, OTHER_USER, user);
        jdbc.update("""
            INSERT INTO order_items(order_item_id,order_id,prod_id,building_id,order_quantity,order_price) VALUES
            (932001,932001,932002,932001,5,5000),(932002,932002,932001,932001,3,3000),
            (932003,932003,932001,932001,9,9000)
            """);
        jdbc.update("""
            INSERT INTO payment_refund(refund_id,payment_id,refund_price,refund_st) VALUES
            (932001,932001,2000,'done'),(932002,932001,1000,'failed')
            """);
        jdbc.update("INSERT INTO payment_refund_item VALUES (932001,932001,2),(932002,932001,1)");

        var users = mock(UserRepository.class);
        var tenant = User.builder().userId(OTHER_USER).userRole(UserRole.tenant).userSt(UserStatus.active).build();
        when(users.findById(OTHER_USER)).thenReturn(Optional.of(tenant));
        var zone = ZoneId.of("Asia/Seoul");
        var start = Instant.parse("2032-02-28T15:00:00Z");
        var encoder = Base64.getUrlEncoder();
        var actor = encoder.encodeToString(OTHER_USER.getBytes(StandardCharsets.UTF_8));
        var other = encoder.encodeToString(user.getBytes(StandardCharsets.UTF_8));
        var request = new ObjectMapper().convertValue(
            Map.of("tool", "recommend_room_service", "userId", OTHER_USER), AiToolRequest.class);
        String token = "synthetic-room-service-token";
        var endpoint = new AiToolController(new AiToolExecutor(jdbc, null, null, null, users, Clock.fixed(start, zone)));
        ReflectionTestUtils.setField(endpoint, "internalToken", token);
        assertThat(endpoint.execute(null, actor, request).getStatusCode().value()).isEqualTo(401);
        assertThat(endpoint.execute(token, null, request).getStatusCode().value()).isEqualTo(401);
        assertThat(endpoint.execute(token, other, request).getStatusCode().value()).isEqualTo(401);
        var result = endpoint.execute(token, actor, request).getBody();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getData()).hasSize(2);
        assertThat(result.getData()).extracting(row -> row.get("prod_id")).containsExactly(932002, 932001);
        assertThat(result.getData()).extracting(row -> row.get("my_quantity")).containsExactly(3L, 0L);
        assertThat(result.getData().getFirst()).containsOnlyKeys("prod_id", "prod_nm", "building_id", "building_nm",
            "prod_price", "my_quantity").containsEntry("building_id", 932001).containsEntry("prod_price", 1000L);
        var history = new ObjectMapper().convertValue(Map.of("tool", "query_my_data", "userId", OTHER_USER,
            "args", Map.of("sql", "SELECT order_item_id FROM order_items WHERE 1=1 ORDER BY order_item_id")), AiToolRequest.class);
        assertThat(endpoint.execute(token, actor, history).getBody().getData())
            .extracting(row -> row.get("order_item_id")).containsExactly(932001, 932002);
        for (long seconds : List.of(-1L, 86400L)) {
            var executor = new AiToolExecutor(jdbc, null, null, null, users, Clock.fixed(start.plusSeconds(seconds), zone));
            assertThat(executor.execute(request).getData()).isEmpty();
        }
        jdbc.update("UPDATE building SET delete_yn='Y' WHERE building_id=932001");
        assertThat(endpoint.execute(token, actor, request).getBody().getData()).isEmpty();
        tenant.changeStatus(UserStatus.inactive);
        assertThat(endpoint.execute(token, actor, request).getStatusCode().value()).isEqualTo(401);
    }

    private AiToolRequest billingRequest(String userId, Map<String, Object> args) {
        return new ObjectMapper().convertValue(Map.of("tool", "read_billing_report", "userId", userId, "args", args),
            AiToolRequest.class);
    }

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        Flyway.configure()
            .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
            .locations("classpath:db/migration")
            .load()
            .migrate();
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            ResultSet owner = statement.executeQuery(
                "SELECT user_id FROM contract GROUP BY user_id ORDER BY COUNT(*) DESC, user_id LIMIT 1");
            assertThat(owner.next()).as("sample data has contracts").isTrue();
            user = owner.getString(1);
            // A second user with personal rows of every kind, which the first user must never see.
            statement.executeUpdate("INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel)"
                + " VALUES ('" + OTHER_USER + "', 'other', 'other@example.com', 'secret-hash', '2000-01-01', '010-0000-0000')");
            // Both users get a complaint and a question. Their category code only has to exist in common_code.
            for (String rowOwner : List.of(user, OTHER_USER)) {
                statement.executeUpdate("INSERT INTO complain (comp_title, user_id, comp_ctnt, code)"
                    + " SELECT 'complaint', '" + rowOwner + "', 'private', code FROM common_code LIMIT 1");
                statement.executeUpdate("INSERT INTO qna (qna_title, user_id, qna_ctnt, code)"
                    + " SELECT 'question', '" + rowOwner + "', 'private', code FROM common_code LIMIT 1");
            }
        }
    }

    @Test
    void everyTableAndProjectionOfTheContractCanBeRead() throws SQLException {
        List<String> reads = new ArrayList<>();
        AiDataContract.OPEN_TABLES.forEach(table -> reads.add("SELECT * FROM " + table));
        for (Map<String, String> projections : List.of(AiDataContract.PUBLIC_PROJECTIONS, AiDataContract.ADMIN_PROJECTIONS)) {
            projections.values().forEach(projection -> reads.add("SELECT * FROM (" + projection + ") t"));
        }
        AiDataContract.USER_SCOPES.values().forEach(scope -> reads.add(
            "SELECT * FROM (" + scope.replace(AiDataContract.USER_ID, AiDataContract.sqlString(user)) + ") t"));
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            for (String read : reads) {
                statement.executeQuery(read + " LIMIT 0").close();
            }
        }
    }

    @Test
    void signedInUserReadsOnlyTheirOwnRowsWhateverTheConditions() throws SQLException {
        assertThat(userIds(Audience.USER, "SELECT c.user_id FROM complain c WHERE c.user_id = '" + OTHER_USER + "' OR 1=1"))
            .containsOnly(user);
        assertThat(userIds(Audience.USER, "SELECT q.user_id FROM contract c, qna q")).containsOnly(user);
        assertThat(userIds(Audience.USER, "SELECT u.user_id FROM users u")).containsExactly(user);
    }

    @Test
    void publicAndAdministratorReadsLeaveOutSecretColumns() throws SQLException {
        for (var audience : List.of(Audience.USER, Audience.ADMIN)) {
            assertThat(columns(audience, "SELECT * FROM orders"))
                .doesNotContain("checkout_key", "checkout_fingerprint");
        }
        assertThat(columns(Audience.PUBLIC, "SELECT * FROM building"))
            .doesNotContain("building_lessor_rrn", "building_lessor_tel", "building_lessor_addr", "building_lessor_nm");
        assertThat(columns(Audience.PUBLIC, "SELECT * FROM room_reservation"))
            .doesNotContain("tour_nm", "tour_tel", "tour_pwd", "tour_contact_normalized");
        assertThat(columns(Audience.ADMIN, "SELECT * FROM room_reservation"))
            .contains("tour_start_at", "tour_end_at", "tour_st")
            .doesNotContain("tour_nm", "tour_tel", "tour_pwd", "tour_contact_normalized");
        assertThat(columns(Audience.ADMIN, "SELECT * FROM users")).contains("user_email").doesNotContain("user_pwd");
        assertThat(columns(Audience.ADMIN, "SELECT * FROM contract")).doesNotContain("lessor_rrn");
        assertThatThrownBy(() -> AiDataContract.readFor("space_reservation_requests", Audience.ADMIN, user))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AiDataContract.readFor("tour_credential_attempts", Audience.ADMIN, user))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AiDataContract.readFor("tour_contact_booking_locks", Audience.ADMIN, user))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AiDataContract.readFor("tour_reservation_requests", Audience.ADMIN, user))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void administratorTourNotificationsExcludeOnlyTheirContactMessages() throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO notification (receiver_id, code, message, target, target_id)
                SELECT user_id, 'TOUR_REQ', 'synthetic visitor contact', 'tour', 930801 FROM users LIMIT 1
                """);
            statement.executeUpdate("""
                INSERT INTO notification (receiver_id, code, message, target, target_id)
                SELECT user_id, 'TOUR_REQ', 'synthetic notice', 'notice', 930802 FROM users LIMIT 1
                """);
            var rewritten = AiSqlRewriter.rewrite("SELECT message FROM notification WHERE target_id IN (930801, 930802)"
                + " ORDER BY target_id", Audience.ADMIN, user);
            try (ResultSet rows = statement.executeQuery(rewritten)) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("message")).isNull();
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("message")).isEqualTo("synthetic notice");
            }
        }
    }

    @Test
    void chatbotReadsPaymentTotalsAndStatesWithoutGatewayCredentialsOrDiagnostics() throws SQLException {
        for (Audience audience : List.of(Audience.USER, Audience.ADMIN)) {
            assertThat(columns(audience, "SELECT * FROM payment"))
                .contains("payment_id", "payment_st", "total_price", "captured_price", "paid_at", "provider")
                .doesNotContain("provider_payment_id", "merchant_uid", "idempotency_key", "approval_lookup_ref");
        }
        assertThat(columns(Audience.ADMIN, "SELECT * FROM payment_intent"))
            .containsExactlyInAnyOrder("payment_intent_id", "payment_id", "provider", "intent_st", "created_at", "updated_at");
        assertThat(columns(Audience.ADMIN, "SELECT * FROM payment_refund"))
            .contains("refund_price", "refund_st", "completed_at")
            .doesNotContain("refund_reason", "request_fingerprint");
        for (String table : List.of("payment_intent", "payment_refund")) {
            assertThatThrownBy(() -> AiDataContract.readFor(table, Audience.USER, user))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void historicalPrivateAlertsDoNotExposeAuthorsOrMessageText() throws SQLException {
        for (Audience audience : Audience.values()) {
            assertThatThrownBy(() -> AiDataContract.readFor("complaint_notification_queue", audience, user))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            var codes = List.of("COMP_NEW", "COMP_URGENT", "COMP_REPLIED", "QNA_NEW", "QNA_ANSWERED",
                    "PAY_FAIL", "PAY_BATCH_FAIL");
            for (String code : codes) {
                statement.executeUpdate("INSERT INTO notification (receiver_id, sender_id, code, message, target, target_id)"
                        + " SELECT user_id, user_id, '" + code + "', 'private sender', 'support', 930803 FROM users LIMIT 1");
            }
            var query = AiSqlRewriter.rewrite("SELECT sender_id, message FROM notification WHERE target_id = 930803",
                    Audience.ADMIN, user);
            try (ResultSet rows = statement.executeQuery(query)) {
                for (int i = 0; i < codes.size(); i++) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("sender_id")).isNull();
                    assertThat(rows.getString("message")).isNull();
                }
            }
        }
    }

    @Test
    void anonymousPostsDoNotNameTheirAuthor() throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO board (board_title, user_id, board_ctnt, anonymity, code)"
                + " SELECT 'anonymous post', '" + user + "', 'hello', 'Y', code FROM common_code LIMIT 1");
        }
        assertThat(userIds(Audience.PUBLIC, "SELECT b.user_id FROM board b WHERE b.board_title = 'anonymous post'"))
            .containsOnly((String) null);
    }

    @Test
    void communityPostsAreSearchedWithTheKeywordAsText() throws SQLException {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO board (board_title, user_id, board_ctnt, code, read_count)"
                + " SELECT 'Laundry room 100% open', '" + user + "', 'washer_dryer notes', code, 1000000 FROM common_code LIMIT 1");
        }
        AiPublicReads reads = publicReads();

        assertThat(reads.searchCommunityPosts("100%", 5)).extracting(row -> row.get("board_title"))
            .containsExactly("Laundry room 100% open");
        assertThat(reads.searchCommunityPosts("washer_dryer", 5)).hasSize(1);
        assertThat(reads.searchCommunityPosts("washer%dryer", 5)).as("% is matched as text").isEmpty();
        assertThat(reads.searchCommunityPosts("' OR 1=1 --", 5)).as("the keyword is a bound value").isEmpty();
        assertThat(reads.searchCommunityPosts("", 3)).as("no keyword: newest posts").hasSize(3)
            .first().satisfies(row -> assertThat(row).containsOnlyKeys("board_id", "board_title", "board_ctnt", "created_at"));
        assertThat(reads.searchCommunityPosts("", 500)).hasSizeLessThanOrEqualTo(AiPublicReads.MAX_POSTS);
        assertThat(reads.popularCommunityPosts(7, 3)).as("most read first").first()
            .satisfies(row -> assertThat(row.get("board_title")).isEqualTo("Laundry room 100% open"));
    }

    @Test
    void roomsForTheEmbeddingIndexCarryTheirBuildingWithoutLessorDetails() {
        List<Map<String, Object>> rooms = publicReads().roomsForEmbedding();
        assertThat(rooms).isNotEmpty();
        assertThat(rooms.get(0)).containsKeys("room_id", "room_desc", "building_nm", "building_addr")
            .doesNotContainKeys("building_lessor_nm", "building_lessor_rrn");
    }

    private static AiPublicReads publicReads() {
        return new AiPublicReads(new JdbcTemplate(
            new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())));
    }

    private static List<String> userIds(Audience audience, String sql) throws SQLException {
        String rewritten = AiSqlRewriter.rewrite(sql, audience, user);
        List<String> ids = new ArrayList<>();
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(rewritten)) {
            while (rows.next()) {
                ids.add(rows.getString(1));
            }
        }
        assertThat(ids).as("query returns rows: " + rewritten).isNotEmpty();
        return ids;
    }

    private static Set<String> columns(Audience audience, String sql) throws SQLException {
        String rewritten = AiSqlRewriter.rewrite(sql, audience, user);
        Set<String> names = new HashSet<>();
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(rewritten + " LIMIT 0")) {
            ResultSetMetaData meta = rows.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                names.add(meta.getColumnLabel(i));
            }
        }
        return names;
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }
}
