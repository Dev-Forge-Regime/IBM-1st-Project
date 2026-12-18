package org.myweb.uniplace.domain.ai.application.usecase;

import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.tool.AiDataContract;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ReviewInfoUseCase extends AbstractForwardUseCase {
    private static final Set<String> SORTS = Set.of("rating", "read_count", "like_count", "created_at", "review_id");
    private final NamedParameterJdbcTemplate jdbc;

    public ReviewInfoUseCase(AiGateway aiGateway, NamedParameterJdbcTemplate jdbc) {
        super(aiGateway);
        this.jdbc = jdbc;
    }

    @Override
    protected AiIntent getIntent() { return AiIntent.REVIEW_INFO; }

    @Override
    public AiGatewayResponse execute(AiGatewayRequest request) {
        // The chat controller wraps the original request, including its slots, in the gateway slots.
        Map<?, ?> envelope = request.getSlots() == null ? Map.of() : request.getSlots();
        Map<?, ?> input = envelope.get("slots") instanceof Map<?, ?> nested ? nested : envelope;
        String sort = text(input, "sort_by", "sortBy").toLowerCase(Locale.ROOT);
        if (!SORTS.contains(sort)) sort = "created_at";
        String direction = "asc".equalsIgnoreCase(text(input, "sort_order", "sortOrder")) ? "asc" : "desc";
        Integer limit = number(input, "limit");
        var params = new MapSqlParameterSource()
                .addValue("room", number(input, "room_id", "roomId"))
                .addValue("min", number(input, "min_rating", "minRating"))
                .addValue("max", number(input, "max_rating", "maxRating"))
                .addValue("building", text(input, "building_nm", "buildingNm"))
                .addValue("limit", limit == null ? 10 : Math.clamp(limit, 1, 20));

        // Only the allowlisted identifiers above are interpolated. All filters are bound values.
        String sql = """
                SELECT r.review_id, b.building_nm, rm.room_no, r.room_id, r.rating,
                       r.review_title AS title, r.review_ctnt AS content, r.read_count, r.like_count, r.created_at
                  FROM (%s) r
                  JOIN rooms rm ON rm.room_id = r.room_id AND rm.delete_yn = 'N'
                  JOIN building b ON b.building_id = rm.building_id AND b.delete_yn = 'N'
                 WHERE (:room IS NULL OR r.room_id = :room)
                   AND (:min IS NULL OR r.rating >= :min)
                   AND (:max IS NULL OR r.rating <= :max)
                   AND (:building = '' OR LOCATE(LOWER(:building), LOWER(b.building_nm)) > 0)
                 ORDER BY r.%s %s, r.review_id DESC LIMIT :limit
                """.formatted(AiDataContract.PUBLIC_REVIEWS, sort, direction);
        List<Map<String, Object>> items = jdbc.queryForList(sql, params);
        for (var item : items) {
            Object created = item.get("created_at");
            if (created instanceof Timestamp timestamp) created = timestamp.toLocalDateTime();
            if (created != null) item.put("created_at", created.toString());
        }
        return super.execute(AiGatewayRequest.builder()
                .intent(request.getIntent()).userId(request.getUserId()).userSegment(request.getUserSegment())
                .prompt(request.getPrompt()).slots(Map.of("sort_by", sort, "sort_order", direction, "items", items))
                .build());
    }

    private static String text(Map<?, ?> slots, String... keys) {
        for (String key : keys) {
            Object value = slots.get(key);
            if (value != null && !value.toString().isBlank()) return value.toString().trim();
        }
        return "";
    }

    private static Integer number(Map<?, ?> slots, String... keys) {
        try {
            return Integer.valueOf(text(slots, keys));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
