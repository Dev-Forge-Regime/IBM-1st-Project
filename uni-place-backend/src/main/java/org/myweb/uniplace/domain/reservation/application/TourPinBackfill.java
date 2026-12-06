package org.myweb.uniplace.domain.reservation.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class TourPinBackfill implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final TourPinProtection pinProtection;
    private final boolean enabled;

    TourPinBackfill(JdbcTemplate jdbc, TourPinProtection pinProtection,
                    @Value("${TOUR_PIN_BACKFILL_ENABLED:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.pinProtection = pinProtection;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        var storedVersions = jdbc.queryForList("""
                SELECT DISTINCT SUBSTRING_INDEX(tour_pin_token, ':', 1)
                FROM room_reservation WHERE tour_pin_token IS NOT NULL
                """, String.class);
        if ((enabled || !storedVersions.isEmpty()) && !pinProtection.writesProtectedPins()) {
            throw new IllegalStateException("Protected tour PIN storage requires TOUR_PIN_WRITE_KEY");
        }
        if (!storedVersions.stream().allMatch(pinProtection::canReadVersion)) {
            throw new IllegalStateException("TOUR_PIN_KEYS does not cover all stored tour PIN versions");
        }
    }

    @Transactional
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void migrateBatch() {
        if (!enabled) {
            return;
        }
        if (!pinProtection.writesProtectedPins()) {
            throw new IllegalStateException("Tour PIN backfill requires TOUR_PIN_WRITE_KEY");
        }
        var batch = jdbc.query("""
                SELECT tour_id, tour_contact_normalized, tour_pwd FROM room_reservation
                WHERE tour_pin_token IS NULL AND tour_pwd IS NOT NULL
                ORDER BY tour_id LIMIT 100
                """, (row, number) -> new Object[] {
                    pinProtection.newToken(row.getString(2), row.getString(3)), row.getInt(1), row.getString(3)
                });
        jdbc.batchUpdate("""
                UPDATE room_reservation SET tour_pin_token = ?, tour_pwd = NULL, updated_at = updated_at
                WHERE tour_id = ? AND tour_pin_token IS NULL AND tour_pwd = ?
                """, batch);
    }
}
