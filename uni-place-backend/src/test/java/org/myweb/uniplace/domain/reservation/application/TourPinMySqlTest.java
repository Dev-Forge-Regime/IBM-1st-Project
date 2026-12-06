package org.myweb.uniplace.domain.reservation.application;

import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class TourPinMySqlTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final String PHONE = "01000000902";
    private static final String PIN = "0231";
    private static final String REQUEST = "b".repeat(32);

    private final String firstKey = key("v1", (byte) 1);
    private final String secondKey = key("v2", (byte) 2);
    private final TourPinProtection old = new TourPinProtection(firstKey, "v1");
    private final TourPinProtection rotated = new TourPinProtection(firstKey + "," + secondKey, "v2");

    @Autowired JdbcTemplate jdbc;
    @Autowired TourReservationRepository tours;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", MYSQL::getJdbcUrl);
        props.add("spring.datasource.username", MYSQL::getUsername);
        props.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test
    void verifiesBothKeyVersionsAndLegacyRowsBeforePaginating() {
        insert(900101, "requested", PIN, null);
        insert(900102, "confirmed", null, old.newToken(PHONE, PIN));
        insert(900103, "confirmed", "4321", rotated.newToken(PHONE, PIN));
        jdbc.update("INSERT INTO tour_reservation_requests (idempotency_key, tour_id) VALUES (?, ?)", REQUEST, 900102);

        var tokens = rotated.lookupTokens(PHONE, PIN);
        var page = tours.findByCredentials(PHONE, PIN, tokens, TourStatus.confirmed,
                PageRequest.of(1, 1, Sort.by("tourId")));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).extracting("tourId").containsExactly(900103);
        assertThat(tours.findByCredentials(PHONE, PIN, tokens, null, PageRequest.of(0, 10)).getTotalElements())
                .isEqualTo(3);
        assertThat(tours.findTourByRequestAndCredentials(REQUEST, PHONE, PIN, tokens)).isPresent();
        assertThat(tours.findByCredentialsForUpdate(900101, PHONE, PIN, tokens)).isPresent();
        assertThat(tours.findByCredentialsForUpdate(900103, PHONE, "4321", rotated.lookupTokens(PHONE, "4321")))
                .isEmpty();
        assertThat(tours.findTourByRequestAndCredentials(REQUEST, PHONE, "4321", rotated.lookupTokens(PHONE, "4321")))
                .isEmpty();
        assertThat(tours.existsByCredentials("01000000903", PIN, rotated.lookupTokens("01000000903", PIN))).isFalse();

        new TourPinBackfill(jdbc, rotated, false).run(null);
        var missingOldKey = new TourPinBackfill(jdbc, new TourPinProtection(secondKey, "v2"), false);
        assertThatThrownBy(() -> missingOldKey.run(null)).hasMessageContaining("stored tour PIN versions");
    }

    @Test
    void restartsAPlaintextBackfillWithoutChangingTheBookingOrRequestLink() {
        for (int id = 900111; id <= 900211; id++) {
            insert(id, "requested", PIN, null);
        }
        jdbc.update("INSERT INTO tour_reservation_requests (idempotency_key, tour_id) VALUES (?, ?)", REQUEST, 900111);
        var before = jdbc.queryForMap("""
                SELECT tour_st, tour_start_at, updated_at FROM room_reservation WHERE tour_id = 900111
                """);

        var migration = new TourPinBackfill(jdbc, old, true);
        migration.run(null);
        int originalPlaintext = plaintextCount();
        migration.migrateBatch();
        assertThat(plaintextCount()).isEqualTo(originalPlaintext - 100);

        var afterRestart = new TourPinBackfill(jdbc, rotated, true);
        afterRestart.run(null);
        afterRestart.migrateBatch();
        afterRestart.migrateBatch();
        assertThat(plaintextCount()).isZero();
        assertThat(jdbc.queryForMap("""
                SELECT tour_st, tour_start_at, updated_at FROM room_reservation WHERE tour_id = 900111
                """)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT tour_pin_token FROM room_reservation WHERE tour_id = 900211",
                String.class)).startsWith("v2:");
        assertThat(tours.findTourByRequestAndCredentials(REQUEST, PHONE, PIN, rotated.lookupTokens(PHONE, PIN)))
                .isPresent();
    }

    private void insert(int id, String status, String plaintext, String token) {
        jdbc.update("""
                INSERT INTO room_reservation
                    (tour_id, building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st,
                     tour_pwd, tour_pin_token, updated_at)
                SELECT ?, building_id, room_id, DATE_ADD('2042-12-17 10:00:00', INTERVAL ? MINUTE),
                       DATE_ADD('2042-12-17 11:00:00', INTERVAL ? MINUTE), 'PIN fixture', '010-0000-0902',
                       ?, ?, ?, '2042-12-01 00:00:00'
                FROM rooms ORDER BY room_id LIMIT 1
                """, id, id - 900000, id - 900000, status, plaintext, token);
    }

    private int plaintextCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM room_reservation WHERE tour_pwd IS NOT NULL", Integer.class);
    }

    private static String key(String version, byte fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, fill);
        return version + ":" + Base64.getEncoder().encodeToString(bytes);
    }
}
