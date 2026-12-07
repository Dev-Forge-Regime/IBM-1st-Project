package org.myweb.uniplace.domain.reservation.application;

import java.text.Normalizer;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TourCredentialAttempts {

    private static final int MAX_ATTEMPTS = 10;
    public static final int WINDOW_SECONDS = 900;

    private final JdbcTemplate jdbc;

    @Transactional(noRollbackFor = BusinessException.class)
    public void check(String phone) {
        if (phone == null || phone.length() > 20) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        var normalized = new StringBuilder(phone.length());
        Normalizer.normalize(phone, Normalizer.Form.NFKC).codePoints()
                .map(codePoint -> Character.digit(codePoint, 10))
                .filter(digit -> digit >= 0)
                .forEach(normalized::append);
        String digits = normalized.toString();
        if (digits.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        // The upsert holds this phone's row lock until the count is read and committed.
        jdbc.update("""
            INSERT INTO tour_credential_attempts (phone_key, attempts, expires_at)
            VALUES (UNHEX(SHA2(?, 256)), 1, TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6)))
            ON DUPLICATE KEY UPDATE
                attempts = IF(expires_at <= UTC_TIMESTAMP(6), 1, LEAST(attempts + 1, ?)),
                expires_at = IF(expires_at <= UTC_TIMESTAMP(6), TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6)), expires_at)
            """, digits, WINDOW_SECONDS, MAX_ATTEMPTS + 1, WINDOW_SECONDS);
        int attempts = jdbc.queryForObject("""
            SELECT attempts FROM tour_credential_attempts WHERE phone_key = UNHEX(SHA2(?, 256))
            """, Integer.class, digits);
        if (attempts > MAX_ATTEMPTS) {
            throw new BusinessException(ErrorCode.TOUR_CREDENTIAL_ATTEMPTS_EXCEEDED);
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void deleteExpired() {
        jdbc.update("""
            DELETE FROM tour_credential_attempts WHERE expires_at <= UTC_TIMESTAMP(6)
            ORDER BY expires_at LIMIT 1000
            """);
    }
}
