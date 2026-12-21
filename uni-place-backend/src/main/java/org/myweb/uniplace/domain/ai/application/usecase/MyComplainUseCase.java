package org.myweb.uniplace.domain.ai.application.usecase;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.support.domain.entity.Complain;
import org.myweb.uniplace.domain.support.domain.enums.ComplainStatus;
import org.myweb.uniplace.domain.support.repository.ComplainRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

@Component
public class MyComplainUseCase extends AbstractForwardUseCase {
    private final ComplainRepository complaints;

    public MyComplainUseCase(AiGateway gateway, ComplainRepository complaints) {
        super(gateway);
        this.complaints = complaints;
    }

    @Override
    protected AiIntent getIntent() { return AiIntent.MY_COMPLAIN; }

    @Override
    public AiGatewayResponse execute(AiGatewayRequest request) {
        String userId = request.getUserId();
        if (userId == null || userId.isBlank()) {
            return super.execute(AiGatewayRequest.builder().intent(getIntent())
                    .slots(Map.of("auth_required", true)).build());
        }

        Map<?, ?> fields = request.getSlots() == null ? Map.of() : request.getSlots();
        Map<?, ?> filters = fields.get("slots") instanceof Map<?, ?> nested ? nested : fields;
        String order = "asc".equalsIgnoreCase(text(filters, "sort_order", "sortOrder")) ? "asc" : "desc";
        var sort = Sort.by(Sort.Direction.fromString(order), "createdAt", "compId");
        var page = PageRequest.of(0, limit(filters), sort);
        String keyword = text(filters, "comp_keyword", "compKeyword", "keyword");
        String state = text(filters, "comp_st", "compSt", "status");
        ComplainStatus status = null;
        if (state != null && !"all".equalsIgnoreCase(state)) {
            try {
                status = ComplainStatus.valueOf(state.toLowerCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        }
        List<Map<String, Object>> items = complaints.searchMine(userId, null, status, keyword, page)
                .stream().map(MyComplainUseCase::summary).toList();
        return super.execute(AiGatewayRequest.builder().intent(getIntent()).userId(userId)
                .slots(Map.of("items", items, "sort_by", "created_at", "sort_order", order)).build());
    }

    private static Map<String, Object> summary(Complain complaint) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("comp_id", complaint.getCompId());
        item.put("title", complaint.getCompTitle());
        item.put("status", complaint.getCompSt().name());
        item.put("created_at", complaint.getCreatedAt().toString());
        item.put("reply_ck", complaint.getReplyCk());
        return item;
    }

    private static int limit(Map<?, ?> filters) {
        try {
            return Math.clamp(Integer.parseInt(text(filters, "limit")), 1, 20);
        } catch (NumberFormatException ignored) {
            return 20;
        }
    }

    private static String text(Map<?, ?> fields, String... names) {
        for (String key : names) {
            Object value = fields.get(key);
            if (value != null && !value.toString().isBlank()) return value.toString().trim();
        }
        return null;
    }
}
