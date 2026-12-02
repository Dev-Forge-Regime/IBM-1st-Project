package org.myweb.uniplace.domain.reservation.application;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ActiveSpaceSlotMigrationMySqlTest {
    @Container
    static final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @Test
    void upgradePreservesActiveAndHistoricalBookingsForTheSameSlot() {
        var dataSource = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        Flyway.configure().dataSource(dataSource).target("14").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        var template = jdbc.queryForMap("""
                SELECT building_id, space_id, user_id FROM space_reservations ORDER BY reservation_id LIMIT 1
                """);
        for (String status : List.of("cancelled", "ended", "requested")) {
            jdbc.update("""
                    INSERT INTO space_reservations
                        (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people, sr_st)
                    VALUES (?, ?, ?, '2040-01-02 10:00', '2040-01-02 12:00', 1, ?)
                    """, template.get("building_id"), template.get("space_id"), template.get("user_id"), status);
        }

        var latest = Flyway.configure().dataSource(dataSource).load();
        latest.migrate();
        latest.validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM space_reservation_requests", Integer.class)).isZero();

        var rows = jdbc.queryForList("""
                SELECT CONCAT(sr_st, '/', IF(active_slot_start <=> sr_start_at, 'occupied', 'free'))
                FROM space_reservations WHERE space_id = ? AND sr_start_at = '2040-01-02 10:00'
                """, String.class, template.get("space_id"));
        assertThat(rows).containsExactlyInAnyOrder("cancelled/free", "ended/free", "requested/occupied");
    }
}
