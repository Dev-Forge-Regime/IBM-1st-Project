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
            (97110,'user1',2,'monthly_charge',97110,100,100,'fixture','audit-10','cancelled')
            """);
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
            (97107,30,'done'), (97107,NULL,'done'), (97109,100,'done'), (97110,100,'done')
            """);

        var sql = Files.readString(Path.of("scripts/audit_payments.sql"));
        assertThat(db.queryForList(sql))
            .filteredOn(row -> (int) row.get("payment_id") >= 97101)
            .extracting(row -> row.get("payment_id"), row -> row.get("issue"))
            .containsExactly(tuple(97102, "CHARGE_MISMATCH"), tuple(97103, "CANCELLED_REFUND_GAP"),
                tuple(97104, "OVER_REFUND"), tuple(97107, "UNKNOWN_REFUND"), tuple(97108, "CHARGE_MISMATCH"),
                tuple(97109, "FULLY_REFUNDED_STILL_PAID"), tuple(97110, "CANCELLED_STILL_LINKED"));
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
