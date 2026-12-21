package org.myweb.uniplace.domain.buildingaccess;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.myweb.uniplace.domain.buildingaccess.BuildingAccess.*;

@Service
@RequiredArgsConstructor
class BuildingDelegations {
    private final JdbcTemplate db;
    private final CurrentAdministrator administrators;

    private static final String RECORDS = """
            SELECT d.delegation_id, d.building_id, b.building_nm, d.user_id, d.scope,
                   d.granted_at, d.expires_at, d.revoked_at,
                   CASE WHEN d.revoked_at IS NOT NULL THEN 'REVOKED'
                        WHEN d.expires_at <= UTC_TIMESTAMP(6) THEN 'EXPIRED' ELSE 'ACTIVE' END AS grant_status
            FROM building_delegation d JOIN building b ON b.building_id = d.building_id
            """;
    private static final String ACTIVE = """
            d.revoked_at IS NULL AND d.granted_at <= UTC_TIMESTAMP(6) AND d.expires_at > UTC_TIMESTAMP(6)
            AND b.delete_yn = 'N' AND u.user_st = 'active' AND u.delete_yn = 'N' AND u.user_role IN ('user','tenant')
            """;
    private static final RowMapper<Delegation> ROW = (rs, index) -> {
        var revoked = rs.getObject("revoked_at", LocalDateTime.class);
        return new Delegation(rs.getInt("delegation_id"), rs.getInt("building_id"), rs.getString("building_nm"),
                rs.getString("user_id"), Scope.valueOf(rs.getString("scope")),
                rs.getObject("granted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                revoked == null ? null : revoked.toInstant(ZoneOffset.UTC), Status.valueOf(rs.getString("grant_status")));
    };

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Delegation grant(AuthUser actor, int buildingId, Grant request) {
        administrators.require(actor);
        Instant expires = parseExpiry(request.expiresAt());
        // Serialize changes by issuer (including request ID replays) and then by building.
        if (db.queryForList("""
                SELECT user_id FROM users WHERE user_id = ? AND user_role = 'admin'
                AND user_st = 'active' AND delete_yn = 'N' FOR UPDATE
                """, String.class, actor.getUserId()).isEmpty()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        var previous = byRequest(actor.getUserId(), request.requestId());
        if (previous.isPresent()) {
            Delegation saved = previous.get();
            if (saved.buildingId() != buildingId || !saved.userId().equals(request.userId())
                    || !saved.scope().name().equals(request.scope()) || !saved.expiresAt().equals(expires)) {
                throw new BusinessException(ErrorCode.DELEGATION_CONFLICT);
            }
            return saved;
        }
        if (db.queryForList("""
                SELECT building_id FROM building WHERE building_id = ? AND delete_yn = 'N' FOR UPDATE
                """, Integer.class, buildingId).isEmpty()) {
            throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
        }
        var accounts = db.queryForList("""
                SELECT user_id FROM users WHERE user_id = ? AND user_role IN ('user', 'tenant')
                  AND user_st = 'active' AND delete_yn = 'N' FOR SHARE
                """, String.class, request.userId());
        if (!accounts.contains(request.userId())) {
            throw new BusinessException(ErrorCode.DELEGATION_ACCOUNT);
        }
        if (activeId(request.userId(), buildingId, Scope.valueOf(request.scope())).isPresent()) {
            throw new BusinessException(ErrorCode.DELEGATION_CONFLICT);
        }
        int inserted = db.update("""
                INSERT INTO building_delegation (building_id, user_id, scope, granted_by, request_id, granted_at, expires_at)
                SELECT ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), ? WHERE UTC_TIMESTAMP(6) < ?
                """, buildingId, request.userId(), request.scope(), actor.getUserId(), request.requestId(),
                LocalDateTime.ofInstant(expires, ZoneOffset.UTC), LocalDateTime.ofInstant(expires, ZoneOffset.UTC));
        if (inserted == 0) {
            throw new BusinessException(ErrorCode.DELEGATION_EXPIRY);
        }
        return byRequest(actor.getUserId(), request.requestId()).orElseThrow();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Delegation revoke(AuthUser actor, int buildingId, int delegationId) {
        administrators.require(actor);
        db.update("""
                UPDATE building_delegation SET revoked_at = UTC_TIMESTAMP(6), revoked_by = ?
                WHERE building_id = ? AND delegation_id = ? AND revoked_at IS NULL AND expires_at > UTC_TIMESTAMP(6)
                """, actor.getUserId(), buildingId, delegationId);
        return db.query(RECORDS + "WHERE d.building_id = ? AND d.delegation_id = ?", ROW, buildingId, delegationId)
                .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.DELEGATION_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public PageResponse<Delegation> history(AuthUser actor, int buildingId, PageRequest page) {
        administrators.require(actor);
        long total = db.queryForObject("SELECT COUNT(*) FROM building_delegation WHERE building_id = ?", Long.class, buildingId);
        var rows = db.query(RECORDS + "WHERE d.building_id = ? ORDER BY d.delegation_id DESC LIMIT ? OFFSET ?",
                ROW, buildingId, page.getPageSize(), page.getOffset());
        return PageResponse.of(new PageImpl<>(rows, page, total));
    }

    public List<Delegation> mine(AuthUser actor) {
        return db.query(RECORDS + " JOIN users u ON u.user_id = d.user_id WHERE d.user_id = ? AND " + ACTIVE
                + " ORDER BY b.building_nm, d.building_id, d.scope", ROW, accountId(actor));
    }

    // This ID also binds an in-flight summary to the exact grant that authorized its counts.
    int requireRead(AuthUser actor, int buildingId, Scope scope) {
        String userId = accountId(actor);
        if ("admin".equalsIgnoreCase(actor.getRole())) {
            // A request-scoped persistence context can still hold the pre-call administrator.
            var access = db.queryForList("""
                    SELECT EXISTS(SELECT 1 FROM building WHERE building_id = ? AND delete_yn = 'N')
                    FROM users WHERE user_id = ? AND user_role = 'admin' AND user_st = 'active' AND delete_yn = 'N'
                    """, Boolean.class, buildingId, userId);
            if (access.isEmpty()) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }
            if (!access.getFirst()) {
                throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
            }
            return 0;
        }
        return activeId(userId, buildingId, scope).orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN));
    }

    private String accountId(AuthUser actor) {
        if (actor == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if ("guest".equalsIgnoreCase(actor.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return actor.getUserId();
    }

    private Optional<Integer> activeId(String userId, int buildingId, Scope scope) {
        return db.queryForList("""
                SELECT d.delegation_id FROM building_delegation d
                JOIN building b ON b.building_id = d.building_id JOIN users u ON u.user_id = d.user_id
                WHERE d.user_id = ? AND d.building_id = ? AND d.scope = ? AND
                """ + ACTIVE, Integer.class, userId, buildingId, scope.name()).stream().findFirst();
    }

    private Optional<Delegation> byRequest(String issuer, String requestId) {
        return db.query(RECORDS + "WHERE d.granted_by = ? AND d.request_id = ?", ROW, issuer, requestId)
                .stream().findFirst();
    }

    private Instant parseExpiry(String value) {
        try {
            Instant expires = Instant.parse(value).truncatedTo(ChronoUnit.MICROS);
            int year = expires.atOffset(ZoneOffset.UTC).getYear();
            if (year >= 1000 && year <= 9999) {
                return expires;
            }
        } catch (DateTimeException ignored) {
            // MySQL DATETIME is stored at microsecond precision in UTC.
        }
        throw new BusinessException(ErrorCode.DELEGATION_EXPIRY);
    }
}
