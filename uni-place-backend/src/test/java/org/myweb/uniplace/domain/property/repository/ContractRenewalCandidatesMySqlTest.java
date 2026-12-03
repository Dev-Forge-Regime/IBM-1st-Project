package org.myweb.uniplace.domain.property.repository;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class ContractRenewalCandidatesMySqlTest {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");
    private static final int BUILDING = 730001;
    private static final int OTHER_BUILDING = 730002;
    private static final int DELETED_BUILDING = 730003;
    private static final int CURRENT = 731001;
    private static final long RENT = 2_147_483_648L;

    @Autowired private RoomRepository rooms;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test
    void ordersEligibleRoomsByRentDistanceBeforeApplyingTheLimit() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn) VALUES
                (?, 'Renewal fixture', 'fixture', 'N'), (?, 'Other fixture', 'fixture', 'N'),
                (?, 'Deleted fixture', 'fixture', 'Y')
            """, BUILDING, OTHER_BUILDING, DELETED_BUILDING);
        room(CURRENT, BUILDING, RENT, "available", "N");
        room(731002, BUILDING, RENT + 3, "available", "N");
        room(731003, BUILDING, RENT - 3, "available", "N");
        room(731004, BUILDING, RENT, "contracted", "N");
        room(731005, BUILDING, RENT, "available", "Y");
        room(731006, OTHER_BUILDING, RENT, "available", "N");
        room(731007, DELETED_BUILDING, RENT, "available", "N");
        room(731008, BUILDING, RENT + 200_001, "available", "N");
        for (int id = 731010; id < 731045; id++) {
            room(id, BUILDING, RENT + 200_000, "available", "N");
        }

        var selected = rooms.findRenewalCandidates(BUILDING, CURRENT, BigDecimal.valueOf(RENT),
            BigDecimal.valueOf(RENT - 200_000), BigDecimal.valueOf(RENT + 200_000), PageRequest.of(0, 3));
        assertThat(selected).extracting(Room::getRoomId).containsExactly(731002, 731003, 731010);
        assertThat(selected.getFirst().getRentPrice()).isEqualByComparingTo(BigDecimal.valueOf(RENT + 3));
        assertThat(rooms.findRenewalCandidates(DELETED_BUILDING, null, null, null, null, PageRequest.of(0, 3)))
            .isEmpty();
    }

    private void room(int roomId, int building, long rent, String status, String deleted) {
        jdbc.update("""
            INSERT INTO rooms (room_id, building_id, room_no, floor, room_size, rent_price, room_st, delete_yn)
            VALUES (?, ?, ?, 2, 23, ?, ?, ?)
            """, roomId, building, roomId - 731000, rent, status, deleted);
    }
}
