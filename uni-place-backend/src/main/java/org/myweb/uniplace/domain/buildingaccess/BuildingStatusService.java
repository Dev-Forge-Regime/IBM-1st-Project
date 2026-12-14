package org.myweb.uniplace.domain.buildingaccess;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.myweb.uniplace.domain.buildingaccess.BuildingAccess.*;

@Service
@RequiredArgsConstructor
class BuildingStatusService {
    private final JdbcTemplate db;
    private final BuildingDelegations delegations;
    private final BuildingStatusClient client;

    private static final String CONTRACTS = """
            FROM contract c JOIN rooms r ON r.room_id = c.room_id
            WHERE c.access_building_id = ? AND r.building_id = c.access_building_id AND r.delete_yn = 'N'
            """;
    private static final String INSPECTIONS = """
            FROM inspection i
            LEFT JOIN rooms r ON i.space_type = 'room' AND r.room_id = i.space_id AND r.delete_yn = 'N'
            LEFT JOIN common_space s ON i.space_type = 'common_space' AND s.space_id = i.space_id
            WHERE i.access_building_id = ? AND i.access_building_id = CASE i.space_type
                WHEN 'building' THEN i.space_id WHEN 'room' THEN r.building_id WHEN 'common_space' THEN s.building_id END
            """;

    PageResponse<ContractRow> contracts(AuthUser actor, int buildingId, PageRequest page) {
        int grant = delegations.requireRead(actor, buildingId, Scope.CONTRACT_READ);
        var result = selectPage(buildingId, page, CONTRACTS,
                "c.contract_id, r.room_no, c.contract_st, c.contract_start, c.contract_end", "c.contract_id",
                (rs, row) -> new ContractRow(rs.getInt("contract_id"), rs.getInt("room_no"),
                        rs.getString("contract_st"), rs.getObject("contract_start", LocalDate.class),
                        rs.getObject("contract_end", LocalDate.class)));
        checkUnchanged(actor, buildingId, Scope.CONTRACT_READ, grant);
        return result;
    }

    PageResponse<InspectionRow> inspections(AuthUser actor, int buildingId, PageRequest page) {
        int grant = delegations.requireRead(actor, buildingId, Scope.INSPECTION_READ);
        var result = selectPage(buildingId, page, INSPECTIONS,
                "i.inspection_id, i.space_type, i.space_id, i.inspection_st, i.created_at", "i.inspection_id",
                (rs, row) -> new InspectionRow(rs.getInt("inspection_id"), rs.getString("space_type"),
                        rs.getInt("space_id"), rs.getString("inspection_st"), rs.getObject("created_at", LocalDateTime.class)));
        checkUnchanged(actor, buildingId, Scope.INSPECTION_READ, grant);
        return result;
    }

    // Only internal, constant projections and joins may enter this query.
    private <T> PageResponse<T> selectPage(int buildingId, PageRequest page, String source, String fields,
                                           String order, RowMapper<T> mapper) {
        long total = db.queryForObject("SELECT COUNT(*) " + source, Long.class, buildingId);
        var rows = db.query("SELECT " + fields + " " + source + " ORDER BY " + order + " DESC LIMIT ? OFFSET ?",
                mapper, buildingId, page.getPageSize(), page.getOffset());
        return PageResponse.of(new PageImpl<>(rows, page, total));
    }

    // No read transaction spans the HTTP call. The second check must see a concurrent revocation.
    Summary summary(AuthUser actor, int buildingId, Scope scope) {
        int grant = delegations.requireRead(actor, buildingId, scope);
        String query = switch (scope) {
            case CONTRACT_READ -> "SELECT c.contract_st, COUNT(*) " + CONTRACTS + " GROUP BY c.contract_st";
            case INSPECTION_READ -> "SELECT i.inspection_st, COUNT(*) " + INSPECTIONS + " GROUP BY i.inspection_st";
        };
        Map<String, Long> counts = new HashMap<>();
        db.query(query, rs -> { counts.put(rs.getString(1), rs.getLong(2)); }, buildingId);
        Summary result = client.summarize(new Counts(scope, counts));
        checkUnchanged(actor, buildingId, scope, grant);
        return result;
    }

    private void checkUnchanged(AuthUser actor, int buildingId, Scope scope, int grant) {
        if (delegations.requireRead(actor, buildingId, scope) != grant) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }
}
