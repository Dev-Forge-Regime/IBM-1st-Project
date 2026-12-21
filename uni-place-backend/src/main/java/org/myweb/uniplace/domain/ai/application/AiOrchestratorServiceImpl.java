package org.myweb.uniplace.domain.ai.application;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.ai.exception.AiServiceException;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class AiOrchestratorServiceImpl implements AiOrchestratorService {

    private final AiIntentRouter aiIntentRouter;
    private static final Set<AiIntent> FAIL_SOFT_INTENTS = EnumSet.of(
        AiIntent.GENERAL_QA,
        AiIntent.AI_AGENT_CHATBOT,
        AiIntent.VOICE_CHATBOT,
        AiIntent.AI_AGENT_RAG_SEARCH,
        AiIntent.COMMUNITY_CONTENT_SEARCH,
        AiIntent.BUILDING_LIST,
        AiIntent.REVIEW_INFO,
        AiIntent.TOUR_INFO,
        AiIntent.COMPANY_INFO,
        AiIntent.ADMIN_CHATBOT
    );

    public AiOrchestratorServiceImpl(AiIntentRouter aiIntentRouter) {
        this.aiIntentRouter = aiIntentRouter;
    }

    @Override
    public AiGatewayResponse handle(AiGatewayRequest request) {
        try {
            return aiIntentRouter.route(request);
        } catch (AiServiceException e) {
            AiIntent intent = request != null ? request.getIntent() : null;
            if (intent != null && FAIL_SOFT_INTENTS.contains(intent) && e.isTransient()) {
                log.warn("[AI_FAIL_SOFT] request_id={} intent={} reason={} upstream_status={}",
                    MDC.get(RequestIdFilter.MDC_KEY), intent, e.getReason(), e.getUpstreamStatus());
                return AiGatewayResponse.builder()
                    .answer(fallbackAnswer(intent))
                    .confidence(0.2)
                    .metadata(Map.of(
                        "error_kind", "AI_TRANSIENT_UPSTREAM",
                        "retryable", true,
                        "fail_soft", true,
                        "intent", intent.name()
                    ))
                    .build();
            }
            throw e;
        }
    }

    private String fallbackAnswer(AiIntent intent) {
        if (intent == AiIntent.ADMIN_CHATBOT) {
            return "관리자 AI 응답이 일시적으로 지연되고 있습니다. 5~10초 후 다시 시도해 주세요.";
        }
        return "AI 응답이 일시적으로 지연되고 있습니다. 잠시 후 다시 시도해 주세요.";
    }
}
