package org.myweb.uniplace.domain.ai.application.gateway;

import java.util.EnumSet;
import java.util.Set;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.ai.exception.AiServiceException;
import org.myweb.uniplace.domain.ai.exception.AiServiceException.Reason;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Component
public class AiGatewayImpl implements AiGateway {

    private static final Set<AiIntent> POLICY_SEARCH_INTENTS = EnumSet.of(
        AiIntent.AI_AGENT_RAG_SEARCH, AiIntent.POLICY_SOURCE_READ, AiIntent.AI_AGENT_CHATBOT, AiIntent.GENERAL_QA,
        AiIntent.VOICE_CHATBOT
    );
    private static final Set<AiIntent> CHAT_LOOKUP_INTENTS = EnumSet.of(
        AiIntent.AI_AGENT_CHATBOT, AiIntent.GENERAL_QA, AiIntent.VOICE_CHATBOT
    );

    private final RestClient restClient;
    private final RestClient recommendationClient;
    private final AiGatewayProperties properties;
    private final UserRepository users;
    private final String internalToken;

    public AiGatewayImpl(
        @Qualifier("aiRestClient") RestClient restClient,
        @Qualifier("aiRecommendationRestClient") RestClient recommendationClient,
        AiGatewayProperties properties,
        UserRepository users, @Value("${ai.internal.token:}") String internalToken
    ) {
        this.restClient = restClient;
        this.recommendationClient = recommendationClient;
        this.properties = properties;
        this.users = users;
        this.internalToken = internalToken.strip();
    }

    @Override
    public AiGatewayResponse execute(AiGatewayRequest request) {
        AiIntent intent = request == null ? null : request.getIntent();
        boolean reservationRecommendation = intent == AiIntent.COMMON_SPACE_RECOMMEND;
        boolean policySource = intent == AiIntent.POLICY_SOURCE_READ;
        boolean purchaseOrder = intent == AiIntent.PAYMENT_ORDER_SUGGESTION || intent == AiIntent.PAYMENT_ORDER_FORM_CREATE;
        boolean adminChat = intent == AiIntent.ADMIN_CHATBOT;
        boolean monthlyStatement = intent == AiIntent.PAYMENT_MONTHLY_STATEMENT;
        boolean protectedDocumentCall = purchaseOrder || adminChat || monthlyStatement || intent == AiIntent.PAYMENT_SUMMARY_DOCUMENT;
        String path = resolvePath(request);
        String owner = protectedDocumentCall ? requireDocumentOwner(request, path, purchaseOrder || adminChat) : null;
        if (!StringUtils.hasText(properties.getBaseUrl())) {
            if (reservationRecommendation) throw new BusinessException(ErrorCode.AI_RECOMMENDATION_UNAVAILABLE);
            if (policySource) throw new BusinessException(ErrorCode.AI_POLICY_SOURCE_UNAVAILABLE);
            if (protectedDocumentCall) throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
            throw new AiServiceException(Reason.NOT_CONFIGURED);
        }

        try {
            RestClient client = reservationRecommendation || policySource ? recommendationClient : restClient;
            AiGatewayResponse response = client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-AI-Contract-Version", properties.getContractVersion())
                .headers(headers -> {
                    if (protectedDocumentCall) {
                        headers.set("X-Internal-Token", internalToken);
                        headers.set(purchaseOrder ? "X-Order-Owner" : "X-Document-Owner", owner);
                        if (adminChat) {
                            headers.set("X-Policy-Role", "admin");
                        }
                    } else {
                        addAccountHeaders(headers, request, path);
                    }
                })
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    HttpStatusCode responseStatus = res.getStatusCode();
                    int status = responseStatus.value();
                    if (policySource) {
                        if (status == 404) throw new BusinessException(ErrorCode.AI_POLICY_SOURCE_NOT_FOUND);
                        if (status == 409) throw new BusinessException(ErrorCode.AI_POLICY_SOURCE_CHANGED);
                        if (status == 422) throw new BusinessException(ErrorCode.BAD_REQUEST);
                        throw new BusinessException(ErrorCode.AI_POLICY_SOURCE_UNAVAILABLE);
                    }
                    if (reservationRecommendation && (responseStatus.is5xxServerError() || status == 408 || status == 429)) {
                        throw new BusinessException(ErrorCode.AI_RECOMMENDATION_UNAVAILABLE);
                    }
                    if (monthlyStatement || (protectedDocumentCall && (status == 401 || status == 403 || status == 503))) {
                        throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
                    }
                    if (intent == AiIntent.PAYMENT_ORDER_FORM_CREATE) {
                        if (status == 400) throw new BusinessException(ErrorCode.AI_ORDER_REQUEST_INVALID);
                        if (status == 409) throw new BusinessException(ErrorCode.AI_ORDER_REQUEST_CONFLICT);
                        if (status == 410) throw new BusinessException(ErrorCode.AI_DOCUMENT_EXPIRED);
                    }
                    throw new AiServiceException(status);
                })
                .body(AiGatewayResponse.class);

            if (response == null) throw new AiServiceException(Reason.EMPTY_RESPONSE);
            return response;
        } catch (ResourceAccessException e) {
            if (reservationRecommendation) throw new BusinessException(ErrorCode.AI_RECOMMENDATION_UNAVAILABLE);
            if (policySource) throw new BusinessException(ErrorCode.AI_POLICY_SOURCE_UNAVAILABLE);
            if (protectedDocumentCall) throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
            throw new AiServiceException(Reason.TRANSPORT);
        } catch (AiServiceException | BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new AiServiceException(Reason.INVALID_RESPONSE);
        }
    }

    private String requireDocumentOwner(AiGatewayRequest request, String path, boolean requiresAdmin) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof AuthUser principal)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if ("guest".equalsIgnoreCase(principal.getRole()) || !principal.getUserId().equals(request.getUserId())
                || (requiresAdmin && !"admin".equals(principal.getRole()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        var currentUser = users.findById(principal.getUserId()).filter(User::canLogin)
            .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        if (requiresAdmin && currentUser.getUserRole() != UserRole.admin) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (internalToken.isEmpty() || path == null || !path.startsWith("/") || path.startsWith("//")) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
        return AiOrderFormClient.encodeOwner(principal.getUserId());
    }

    private void addAccountHeaders(HttpHeaders headers, AiGatewayRequest request, String path) {
        if (request == null || request.getIntent() == null || internalToken.isEmpty()
                || path == null || !path.startsWith("/") || path.startsWith("//")) {
            return;
        }
        boolean chatLookup = CHAT_LOOKUP_INTENTS.contains(request.getIntent());
        boolean policySearch = POLICY_SEARCH_INTENTS.contains(request.getIntent());
        if (!chatLookup && !policySearch) return;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof AuthUser principal)
                || "guest".equalsIgnoreCase(principal.getRole())
                || !principal.getUserId().equals(request.getUserId())) {
            return;
        }
        String role = principal.getRole();
        boolean candidatePolicyRole = policySearch && ("tenant".equals(role) || "admin".equals(role));
        if (!chatLookup && !candidatePolicyRole) return;
        users.findById(principal.getUserId()).filter(User::canLogin)
            .ifPresent(user -> {
                boolean verifiedPolicyRole = candidatePolicyRole && role.equals(user.getUserRole().name());
                if (chatLookup || verifiedPolicyRole) {
                    headers.set("X-Internal-Token", internalToken);
                }
                if (chatLookup) {
                    headers.set("X-AI-Actor", AiOrderFormClient.encodeOwner(principal.getUserId()));
                }
                if (verifiedPolicyRole) {
                    headers.set("X-Policy-Role", role);
                }
            });
    }

    private String resolvePath(AiGatewayRequest request) {
        if (request == null || request.getIntent() == null) return properties.getExecutePath();

        return switch (request.getIntent()) {
            case GENERAL_QA           -> properties.getGeneralQaPath();
            case AI_AGENT_CHATBOT     -> properties.getAiAgentChatbotPath();
            case VOICE_CHATBOT        -> properties.getVoiceChatbotPath();
            case AI_AGENT_RAG_SEARCH  -> properties.getAiAgentRagSearchPath();
            case POLICY_SOURCE_READ   -> properties.getPolicySourcePath();
            case COMMUNITY_CONTENT_SEARCH     -> properties.getCommunityContentSearchPath();
            case COMMUNITY_CONTENT_MODERATION -> properties.getCommunityContentModerationPath();
            case CONTRACT_RENEWAL_RECOMMEND   -> properties.getContractRenewalRecommendPath();
            case CONTRACT_ANOMALY_DETECTION   -> properties.getContractAnomalyDetectionPath();
            case ROOM_AVAILABILITY_SEARCH     -> properties.getRoomAvailabilitySearchPath();
            case COMMON_SPACE_RECOMMEND       -> properties.getCommonSpaceRecommendPath();
            case PAYMENT_SUMMARY_DOCUMENT     -> properties.getPaymentSummaryDocumentPath();
            case PAYMENT_MONTHLY_STATEMENT    -> properties.getPaymentMonthlyStatementPath();
            case PAYMENT_STATUS_SUMMARY       -> properties.getPaymentStatusSummaryPath();
            case PAYMENT_ORDER_SUGGESTION     -> properties.getPaymentOrderSuggestionPath();
            case PAYMENT_ORDER_FORM_CREATE    -> properties.getPaymentOrderFormCreatePath();
            case ROOMSERVICE_STOCK_MONITOR    -> properties.getRoomserviceStockMonitorPath();
            case COMPLAIN_PRIORITY_CLASSIFY   -> properties.getComplainPriorityClassifyPath();
            // ✅ 추가
            case REVIEW_INFO  -> properties.getReviewInfoPath();
            case TOUR_INFO    -> properties.getTourInfoPath();
            case COMPANY_INFO -> properties.getCompanyInfoPath();
            case BUILDING_LIST    -> properties.getBuildingListPath();
            case MY_CONTRACT     -> properties.getMyContractPath();
            case MY_RESERVATION  -> properties.getMyReservationPath();
            case MY_TOUR         -> properties.getMyTourPath();
            case MY_COMPLAIN     -> properties.getMyComplainPath();
            case ADMIN_CHATBOT   -> properties.getAdminChatbotPath();
            default -> properties.getExecutePath();
        };
    }
}
