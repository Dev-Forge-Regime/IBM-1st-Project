package org.myweb.uniplace.domain.inspection.domain.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@Repository
@RequiredArgsConstructor
class InspectionRequestRegistry {
    private final JdbcTemplate jdbc;

    record Receipt(Integer inspectionId, byte[] photoHash) {
        boolean matches(InspectionPhoto photo) {
            return MessageDigest.isEqual(photoHash, hash(photo));
        }

        int requireInspectionId() {
            if (inspectionId == null) {
                throw new BusinessException(ErrorCode.INSPECTION_NOT_FOUND);
            }
            return inspectionId;
        }
    }

    // Serialize duplicate submissions before either request writes a file.
    Receipt reserve(String inspector, String requestId) {
        validate(requestId);
        jdbc.update("""
                INSERT INTO inspection_requests (inspector_id, request_id) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE request_id = request_id
                """, inspector, requestId);
        return find(inspector, requestId, true);
    }

    void attach(String inspector, String requestId, int inspectionId, InspectionPhoto photo) {
        jdbc.update("""
                UPDATE inspection_requests SET inspection_id = ?, photo_hash = ?
                WHERE inspector_id = ? AND request_id = ?
                """, inspectionId, hash(photo), inspector, requestId);
    }

    int lookup(String inspector, String requestId) {
        validate(requestId);
        return find(inspector, requestId, false).requireInspectionId();
    }

    private Receipt find(String inspector, String requestId, boolean lock) {
        return jdbc.query("""
                SELECT inspection_id, photo_hash FROM inspection_requests
                WHERE inspector_id = ? AND request_id = ?
                """ + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new Receipt(rs.getObject(1, Integer.class), rs.getBytes(2)),
                inspector, requestId).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.INSPECTION_NOT_FOUND));
    }

    private static void validate(String requestId) {
        if (requestId == null || !requestId.matches("[a-f0-9]{32}")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private static byte[] hash(InspectionPhoto photo) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(photo.bytes());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
