package org.myweb.uniplace.domain.payment.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@Testcontainers(disabledWithoutDocker = true)
class BillingReconciliationMySqlTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()).load().migrate();
    }

    @Test
    void comparesGrossPaidChargesAndOnlyCompletedRefundsWithoutMultiplyingJoinedRows() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        db.update("""
            INSERT INTO payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                                 captured_price,provider,merchant_uid,payment_st) VALUES
            (97101,'user1',2,'monthly_charge',97101,100,100,'fixture','audit-1','paid'),
            (97102,'user1',2,'monthly_charge',97103,100,100,'fixture','audit-2','paid'),
            (97103,'user1',1,'order',97103,100,100,'fixture','audit-3','cancelled'),
            (97104,'user1',1,'order',97104,100,100,'fixture','audit-4','cancelled'),
            (97105,'user1',2,'monthly_charge',97105,100,100,'fixture','audit-5','cancelled'),
            (97106,'user1',2,'monthly_charge',97106,100,100,'fixture','audit-6','disputed'),
            (97107,'user1',1,'order',97107,100,100,'fixture','audit-7','paid'),
            (97108,'user1',2,'monthly_charge',97108,100,100,'fixture','audit-8','paid'),
            (97109,'user1',1,'order',97109,100,100,'fixture','audit-9','paid'),
            (97110,'user1',2,'monthly_charge',97110,100,100,'fixture','audit-10','cancelled'),
            (97111,'user1',1,'order',97111,100,100,'fixture','audit-11','paid'),
            (97112,'user1',1,'order',97112,100,100,'fixture','audit-12','paid')
            """);
        db.update("UPDATE payment SET idempotency_key='MCB:fixture:97101,97102' WHERE payment_id=97101");
        db.update("""
            INSERT INTO monthly_charge (charge_id,contract_id,charge_type,billing_dt,price,charge_st,payment_id) VALUES
            (97101,1,'rent','2041-01',40,'paid',97101), (97102,1,'rent','2041-02',60,'paid',97101),
            (97103,1,'rent','2041-03',50,'paid',97102), (97104,1,'rent','2041-04',50,'unpaid',NULL),
            (97110,1,'rent','2041-10',100,'paid',97110)
            """);
        db.update("""
            INSERT INTO payment_refund (payment_id,refund_price,refund_st) VALUES
            (97101,30,'done'), (97101,30,'done'), (97101,60,'requested'), (97101,70,'failed'),
            (97103,30,'done'), (97104,80,'done'), (97104,30,'done'), (97105,100,'done'),
            (97107,30,'done'), (97107,NULL,'done'), (97109,100,'done'), (97110,100,'done'),
            (97111,120,'done'), (97111,-30,'done'), (97112,0,'done')
            """);

        var sql = Files.readString(Path.of("scripts/audit_payments.sql"));
        assertThat(db.queryForList(sql))
            .filteredOn(row -> (int) row.get("payment_id") >= 97101)
            .extracting(row -> row.get("payment_id"), row -> row.get("issue"))
            .containsExactly(tuple(97102, "CHARGE_MISMATCH"), tuple(97103, "CANCELLED_REFUND_GAP"),
                tuple(97104, "OVER_REFUND"), tuple(97107, "UNKNOWN_REFUND"), tuple(97108, "CHARGE_MISMATCH"),
                tuple(97109, "FULLY_REFUNDED_STILL_PAID"), tuple(97110, "CANCELLED_STILL_LINKED"),
                tuple(97111, "INVALID_REFUND_AMOUNT"), tuple(97112, "INVALID_REFUND_AMOUNT"));
    }

    @Test
    void checksTheExactChargeSetEvenWhenAmountsAndOwnersMatch() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        db.update("""
            INSERT INTO payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                                 captured_price,provider,merchant_uid,payment_st,idempotency_key) VALUES
            (97001,'user1',2,'monthly_charge',97001,100,100,'fixture','set-1','paid',NULL),
            (97003,'user1',2,'monthly_charge',97003,100,100,'fixture','set-3','paid','MCB:fixture:97003,97004'),
            (97006,'user1',2,'monthly_charge',97006,100,100,'fixture','set-6','paid','MCB:97006,97007'),
            (97008,'user1',2,'monthly_charge',97008,100,100,'fixture','set-8','paid','MCB:fixture:97008'),
            (97010,'user1',2,'monthly_charge',97099,100,100,'fixture','set-10','paid','MCB:fixture:97010'),
            (97011,'user1',2,'monthly_charge',97011,100,100,'fixture','set-11','paid','MCB:fixture:97011,bad'),
            (97012,'user1',2,'monthly_charge',97013,100,100,'fixture','set-12','paid','MCB:97013,97012'),
            (97014,'user1',2,'monthly_charge',97014,100,100,'fixture','set-14','paid','MCB:fixture~96999:97014,97015'),
            (97016,'user1',2,'monthly_charge',97016,100,100,'fixture','set-16','paid','single-16')
            """);
        db.update("""
            INSERT INTO monthly_charge (charge_id,contract_id,charge_type,billing_dt,price,charge_st,payment_id) VALUES
            (97002,1,'rent','2042-01',100,'paid',97001),
            (97003,1,'rent','2042-02',40,'paid',97003), (97005,1,'rent','2042-03',60,'paid',97003),
            (97006,1,'rent','2042-04',100,'paid',97006),
            (97008,1,'rent','2042-05',70,'paid',97008), (97009,1,'rent','2042-06',30,'paid',97008),
            (97010,1,'rent','2042-07',100,'paid',97010),
            (97011,1,'rent','2042-08',100,'paid',97011),
            (97012,1,'rent','2042-09',40,'paid',97012), (97013,1,'rent','2042-10',60,'paid',97012),
            (97014,1,'rent','2042-11',70,'paid',97014), (97015,1,'rent','2042-12',30,'paid',97014),
            (97016,1,'rent','2043-01',100,'paid',97016)
            """);

        var sql = Files.readString(Path.of("scripts/audit_payments.sql"));
        assertThat(db.queryForList(sql))
            .filteredOn(row -> (int) row.get("payment_id") >= 97001 && (int) row.get("payment_id") <= 97016)
            .extracting(row -> row.get("payment_id"), row -> row.get("issue"))
            .containsExactly(tuple(97001, "CHARGE_ID_MISMATCH"), tuple(97003, "CHARGE_ID_MISMATCH"),
                tuple(97006, "CHARGE_ID_MISMATCH"), tuple(97008, "CHARGE_ID_MISMATCH"),
                tuple(97010, "CHARGE_ID_MISMATCH"), tuple(97011, "UNKNOWN_CHARGE_IDS"));
    }

    @Test
    void checksOwnerForEveryChargeAndIgnoresUnsettledPayments() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        db.update("""
            INSERT INTO payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                                 captured_price,provider,merchant_uid,payment_st,idempotency_key) VALUES
            (97021,'user1',2,'monthly_charge',97021,100,100,'fixture','owner-1','paid','MCB:fixture:97021,97022'),
            (97023,'user1',2,'monthly_charge',97023,110,100,'fixture','owner-3','paid',NULL),
            (97024,'user1',1,'order',97024,100,100,'fixture','owner-4','paid',NULL),
            (97025,'user1',2,'monthly_charge',97025,100,0,'fixture','owner-5','ready',NULL),
            (97026,'user1',2,'monthly_charge',97026,100,100,'fixture','owner-6','disputed','MCB:fixture:bad')
            """);
        db.update("""
            INSERT INTO monthly_charge (charge_id,contract_id,charge_type,billing_dt,price,charge_st,payment_id) VALUES
            (97021,1,'rent','2043-02',50,'paid',97021), (97022,2,'rent','2043-02',50,'paid',97021),
            (97023,1,'rent','2043-03',100,'paid',97023), (97024,1,'rent','2043-04',100,'paid',97024),
            (97025,2,'rent','2043-05',100,'unpaid',97025), (97026,2,'rent','2043-06',100,'paid',97026)
            """);

        var sql = Files.readString(Path.of("scripts/audit_payments.sql"));
        assertThat(db.queryForList(sql))
            .filteredOn(row -> (int) row.get("payment_id") >= 97021 && (int) row.get("payment_id") <= 97026)
            .extracting(row -> row.get("payment_id"), row -> row.get("issue"))
            .containsExactly(tuple(97021, "CHARGE_OWNER_MISMATCH"), tuple(97023, "CAPTURE_MISMATCH"),
                tuple(97024, "CHARGE_TARGET_MISMATCH"));
    }

    @Test
    void checksInclusiveDatesAtSeoulMidnightAndPreservesMaintenanceStates() throws Exception {
        try (var source = new SingleConnectionDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword(), true)) {
            var db = new JdbcTemplate(source);
            db.execute("SET time_zone = '+00:00'");
            db.execute("SET timestamp = UNIX_TIMESTAMP('2030-01-31 15:00:00')");
            db.update("INSERT INTO building (building_id, building_nm, building_addr) VALUES (97200,'fixture','fixture')");
            db.update("""
                INSERT INTO rooms (room_id,building_id,room_no,floor,room_size,rent_price,room_st) VALUES
                (97201,97200,1,1,20,100,'available'), (97202,97200,2,1,20,100,'contracted'),
                (97203,97200,3,1,20,100,'repair'), (97204,97200,4,1,20,100,'cleaning'),
                (97205,97200,5,1,20,100,'contracted'), (97206,97200,6,1,20,100,'contracted')
                """);
            String lease = """
                INSERT INTO contract (user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                      contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
                VALUES ('user1',?,'2030-01-01',?,100,1,'active','fixture','000','fixture','fixture')
                """;
            for (int id : new int[]{97201, 97202, 97203, 97204, 97205, 97205, 97206}) {
                db.update(lease, id, id == 97202 ? "2030-01-31" : "2030-02-01");
            }
            var sql = Files.readString(Path.of("scripts/audit_room_occupancy.sql"));
            assertThat(db.query(sql, (rs, i) -> {
                assertThat(rs.getObject("today_kst", LocalDate.class)).isEqualTo(LocalDate.of(2030, 2, 1));
                return tuple(rs.getInt("room_id"), rs.getInt("active_contracts"));
            })).filteredOn(t -> (int) t.toArray()[0] >= 97201)
                .containsExactly(tuple(97201, 1), tuple(97202, 0), tuple(97205, 2));
        }
    }
}
