package org.myweb.uniplace.domain.ai.application.gateway;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.myweb.uniplace.domain.ai.api.dto.response.AiChatResponse;
import org.myweb.uniplace.domain.ai.api.dto.response.ContractRecommendResponse;
import org.myweb.uniplace.domain.ai.api.dto.response.PaymentSummaryResponse;
import org.myweb.uniplace.domain.ai.api.AiController;
import org.myweb.uniplace.domain.ai.api.dto.request.AiAgentChatbotRequest;
import org.myweb.uniplace.domain.ai.api.dto.response.RoomSearchResponse;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.usecase.CommonSpaceRecommendUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.ContractAnomalyUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.ContractRenewalRecommendUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.MyTourUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.PaymentStatusUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.PaymentSummaryUseCase;
import org.myweb.uniplace.domain.ai.application.usecase.RoomAvailabilityUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.buildingaccess.BuildingAccess;
import org.myweb.uniplace.domain.buildingaccess.BuildingStatusClient;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.file.application.AiDocumentAccess;
import org.myweb.uniplace.domain.inspection.domain.infrastructure.InspectionAiClient;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.repository.ServiceGoodsRepository;
import org.myweb.uniplace.domain.property.api.dto.response.RoomSummaryResponse;
import org.myweb.uniplace.domain.property.domain.enums.PetAllowedYn;
import org.myweb.uniplace.domain.property.domain.enums.RentType;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.domain.enums.RoomType;
import org.myweb.uniplace.domain.property.domain.enums.SunDirection;
import org.myweb.uniplace.domain.property.application.BuildingService;
import org.myweb.uniplace.domain.property.application.RoomService;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.CommonSpace;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.domain.property.repository.SpaceRepository;
import org.myweb.uniplace.domain.reservation.application.SpaceSlotAvailability;
import org.myweb.uniplace.domain.reservation.application.TourCredentialAttempts;
import org.myweb.uniplace.domain.reservation.application.TourPinProtection;
import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.repository.SpaceReservationRepository;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.myweb.uniplace.domain.support.domain.enums.ComplainImportance;
import org.myweb.uniplace.domain.support.infrastructure.ComplainAiClient;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.config.AiClientConfig;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.myweb.uniplace.domain.ai.domain.AiIntent.*;

@EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_URL", matches = ".+")
class AiWireContractTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String USER = "wire-contract-tenant";
    private final ObjectMapper json = new ObjectMapper();
    private final AiGatewayProperties properties = new AiGatewayProperties();
    private final PaymentAmountReader paymentAmounts = new PaymentAmountReader(mock(PaymentRefundRepository.class));
    private final UserRepository users = mock(UserRepository.class);
    private final RestClient client;
    private final AiGateway gateway;

    AiWireContractTest() {
        properties.setBaseUrl(System.getenv("UNIPLACE_AI_CONTRACT_URL"));
        var clients = new AiClientConfig();
        client = clients.aiRestClient(properties);
        gateway = new AiGatewayImpl(client, clients.aiRecommendationRestClient(client, properties), properties, users,
            System.getenv().getOrDefault("UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", ""));
    }

    @Test
    void complaintPriorityUsesTheRealSpringRequestAndResponse() {
        var complaints = new ComplainAiClient(client);
        var result = complaints.classify("복도 점검", "복도에서 가스 냄새가 납니다.");
        assertThat(result).isNotNull();
        assertThat(result.importance()).isEqualTo(ComplainImportance.high);
        assertThat(result.reason()).isNotBlank().hasSizeLessThanOrEqualTo(500);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void policySearchUsesTheAuthenticatedCurrentRole() {
        var tenant = mock(User.class);
        when(tenant.canLogin()).thenReturn(true);
        when(tenant.getUserRole()).thenReturn(UserRole.tenant);
        when(users.findById("wire-tenant")).thenReturn(Optional.of(tenant));
        var administrator = mock(User.class);
        when(administrator.canLogin()).thenReturn(true);
        when(administrator.getUserRole()).thenReturn(UserRole.admin);
        when(users.findById("wire-admin")).thenReturn(Optional.of(administrator));

        var publicAnswer = searchPolicy("wire-guest", "guest", "공개정책검증");
        assertThat(publicAnswer.getAnswer()).contains("공개된 이용 기준");
        var publicSource = json.valueToTree(publicAnswer.getMetadata()).at("/policy_sources/0");
        assertThat(openPolicy("wire-guest", "guest", publicSource, publicSource.path("revision").asText()).getAnswer())
            .contains("공개된 이용 기준");
        var denied = searchPolicy("wire-guest", "guest", "운영정책검증");
        assertThat(denied.getAnswer()).contains("확인할 수 있는 정책 문서를 찾지 못했습니다");
        assertThat(denied.getMetadata()).containsEntry("policy_status", "no_evidence")
            .containsEntry("policy_sources", List.of());
        assertThat(searchPolicy("wire-tenant", "tenant", "입주정책검증").getAnswer()).contains("입주자 전용 기준");
        assertThat(searchPolicy("wire-tenant", "tenant", "운영정책검증").getAnswer()).doesNotContain("제한된 운영 기준");
        var allowed = AiChatResponse.from(searchPolicy("wire-admin", "admin", "운영정책검증"));
        assertThat(allowed.getAnswer()).contains("제한된 운영 기준");
        var source = json.valueToTree(allowed.getMetadata()).at("/policy_sources/0");
        assertThat(source.path("path").asText()).isEqualTo("admin/운영.txt");
        assertThat(source.path("version").asText()).matches("[0-9a-f]{12}");
        String revision = source.path("revision").asText();
        assertThat(openPolicy("wire-admin", "admin", source, revision).getAnswer()).contains("제한된 운영 기준");
        assertThatThrownBy(() -> openPolicy("wire-tenant", "tenant", source, revision))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_POLICY_SOURCE_NOT_FOUND));
        assertThatThrownBy(() -> openPolicy("wire-admin", "admin", source, "0".repeat(64)))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_POLICY_SOURCE_CHANGED));

        when(administrator.getUserRole()).thenReturn(UserRole.tenant);
        assertThatThrownBy(() -> openPolicy("wire-admin", "admin", source, revision))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_POLICY_SOURCE_NOT_FOUND));
        assertThat(searchPolicy("wire-admin", "admin", "운영정책검증").getAnswer()).doesNotContain("제한된 운영 기준");
        when(tenant.canLogin()).thenReturn(false);
        assertThat(searchPolicy("wire-tenant", "tenant", "입주정책검증").getAnswer()).doesNotContain("입주자 전용 기준");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void opensEachPolicyEntryFromTheSameSourceRevision() {
        var tenant = mock(User.class);
        when(tenant.canLogin()).thenReturn(true);
        when(tenant.getUserRole()).thenReturn(UserRole.tenant);
        when(users.findById("wire-tenant")).thenReturn(Optional.of(tenant));

        var query = Normalizer.normalize("항목연동검증", Normalizer.Form.NFD);
        var reply = searchPolicy("wire-tenant", "tenant", query);
        var sources = json.valueToTree(reply.getMetadata()).path("policy_sources");
        assertThat(sources.size()).isEqualTo(2);
        assertThat(sources.get(0).path("path").asText()).isEqualTo("tenant/시설.jsonl");
        assertThat(sources.get(1).path("path").asText()).isEqualTo("tenant/시설.jsonl");
        assertThat(sources.get(0).path("entry").intValue()).isZero();
        assertThat(sources.get(1).path("entry").intValue()).isEqualTo(1);
        String revision = sources.get(0).path("revision").asText();
        assertThat(sources.get(1).path("revision").asText()).isEqualTo(revision);
        assertThat(openPolicy("wire-tenant", "tenant", sources.get(0), revision).getAnswer())
            .contains("회의실 운영 기준");
        assertThat(openPolicy("wire-tenant", "tenant", sources.get(1), revision).getAnswer())
            .contains("세탁실 운영 기준");
        assertThatThrownBy(() -> openPolicy("wire-guest", "guest", sources.get(1), revision))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_POLICY_SOURCE_NOT_FOUND));
    }

    private AiGatewayResponse searchPolicy(String userId, String role, String prompt) {
        authenticate(userId, role);
        try {
            return gateway.execute(AiGatewayRequest.builder()
                .intent(AI_AGENT_RAG_SEARCH).userId(userId).prompt(prompt)
                .slots(Map.of("userRole", "admin")).build());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private AiGatewayResponse openPolicy(String userId, String role, JsonNode source, String revision) {
        authenticate(userId, role);
        try {
            return gateway.execute(AiGatewayRequest.builder().intent(POLICY_SOURCE_READ).userId(userId)
                .slots(Map.of("path", source.path("path").asText(), "revision", revision,
                    "entry", source.path("entry").intValue(), "userRole", "admin")).build());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void authenticate(String userId, String role) {
        var principal = new AuthUser(userId, role);
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void purchaseOrdersUseTheAuthenticatedCurrentAdministrator() throws Exception {
        String userId = "wire-order-admin-관리";
        var suggestions = AiGatewayRequest.builder().intent(PAYMENT_ORDER_SUGGESTION).userId(userId)
            .slots(Map.of("buildingId", 2, "items", List.of(Map.of(
                "building_id", 2, "prod_nm", "테스트 비품", "prod_stock", 1, "prod_price", 1200
            )))).build();
        var form = AiGatewayRequest.builder().intent(PAYMENT_ORDER_FORM_CREATE).userId(userId)
            .slots(Map.of("requestId", "e".repeat(32), "buildingId", 2, "approved", true, "approvedItems", List.of(
                Map.of("prod_nm", "테스트 비품", "order_qty", 3, "unit_price", 1200)
            ))).build();
        assertThatThrownBy(() -> gateway.execute(form)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));

        var administrator = mock(User.class);
        when(administrator.canLogin()).thenReturn(true);
        when(administrator.getUserRole()).thenReturn(UserRole.admin);
        when(users.findById(userId)).thenReturn(Optional.of(administrator));
        authenticate(userId, "admin");
        try {
            assertThat(json.valueToTree(gateway.execute(suggestions).getMetadata())
                .at("/suggestions/0/prod_nm").asText()).isEqualTo("테스트 비품");
            var created = gateway.execute(form).getMetadata();
            assertThat(created).containsEntry("request_id", "e".repeat(32)).containsKey("file_name");
            assertThat(gateway.execute(form).getMetadata()).isEqualTo(created);

            String fixtureDirectory = System.getenv("UNIPLACE_AI_CONTRACT_ORDER_DIR");
            if (fixtureDirectory != null) {
                String fileName = (String) created.get("file_name");
                assertThat(fileName).matches("purchase_order_[0-9a-f]{64}\\.xlsx");
                Path directory = Path.of(fixtureDirectory);
                Path workbook = directory.resolve(fileName);
                String actionId = fileName.substring("purchase_order_".length(), fileName.length() - ".xlsx".length());
                Path receipt = directory.resolve(".requests").resolve(actionId + ".json");
                String fingerprint = json.readTree(Files.readAllBytes(receipt)).path("fingerprint").asText();
                assertThat(fingerprint).matches("[0-9a-f]{64}");
                var documents = new AiDocumentAccess(users, mock(JdbcTemplate.class), 30);
                var downloads = new AiOrderFormClient(client, properties, documents);
                ReflectionTestUtils.setField(downloads, "internalToken", System.getenv("UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN"));
                var principal = (AuthUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
                Path staged = Files.createTempFile(directory, "wire-order-", ".backup");
                Files.move(workbook, staged, StandardCopyOption.REPLACE_EXISTING);
                try {
                    assertThatThrownBy(() -> gateway.execute(form)).isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_DOCUMENT_UNAVAILABLE));
                    assertThatThrownBy(() -> downloads.download(fileName, principal))
                        .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_DOCUMENT_UNAVAILABLE));
                    Files.write(receipt, json.writeValueAsBytes(Map.of("fingerprint", fingerprint)));
                    assertThat(downloads.status("e".repeat(32), principal).status()).isEqualTo("unavailable");
                    assertThatThrownBy(() -> gateway.execute(form)).isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_DOCUMENT_UNAVAILABLE));
                    assertThat(workbook).doesNotExist();
                } finally {
                    Files.move(staged, workbook);
                }
                assertThat(gateway.execute(form).getMetadata()).isEqualTo(created);
                assertThat(downloads.status("e".repeat(32), principal).status()).isEqualTo("ready");
                assertThat(downloads.download(fileName, principal).getBody().getByteArray())
                    .isEqualTo(Files.readAllBytes(workbook));
            }

            var otherOwner = AiGatewayRequest.builder().intent(PAYMENT_ORDER_FORM_CREATE).userId("another-admin")
                .slots(form.getSlots()).build();
            assertThatThrownBy(() -> gateway.execute(otherOwner)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

            when(administrator.getUserRole()).thenReturn(UserRole.tenant);
            for (var request : List.of(suggestions, form)) {
                assertThatThrownBy(() -> gateway.execute(request)).isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void buildingSummaryHandlesCountsAndAnOlderServiceWithoutTheEndpoint() {
        var http = new AiClientConfig().aiRecommendationRestClient(client, properties);
        var summaries = new BuildingStatusClient(http, System.getenv("UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN"));
        var contracts = new BuildingAccess.Counts(BuildingAccess.Scope.CONTRACT_READ, Map.of("active", 2L, "requested", 1L));
        var paths = client.get().uri("/openapi.json").retrieve().body(JsonNode.class).path("paths");
        if (!paths.has(BuildingStatusClient.PATH)) {
            // During a rolling upgrade the ordinary lists must still work. The pair smoke test requires summaries.
            assertThatThrownBy(() -> summaries.summarize(contracts)).isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BUILDING_SUMMARY_UNAVAILABLE));
            return;
        }
        assertThat(paths.path(BuildingStatusClient.PATH).has("post")).isTrue();
        assertThat(summaries.summarize(contracts).answer()).isEqualTo("계약 총 3건입니다. 신청 1건, 진행 중 2건입니다.");
        var empty = new BuildingAccess.Counts(BuildingAccess.Scope.INSPECTION_READ, Map.of());
        assertThat(summaries.summarize(empty).answer()).isEqualTo("이 건물에 조회할 점검 기록이 없습니다.");
        assertThatThrownBy(() -> new BuildingStatusClient(http, "wrong-token").summarize(contracts))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BUILDING_SUMMARY_UNAVAILABLE));
    }

    @Test
    void deployedOpenApiIncludesThePathsUsedBySpring() {
        var paths = client.get().uri("/openapi.json").retrieve().body(JsonNode.class).path("paths");
        for (String path : List.of(
                properties.getExecutePath(), properties.getGeneralQaPath(), properties.getAiAgentChatbotPath(),
                properties.getVoiceChatbotPath(), properties.getAdminChatbotPath(), properties.getAiAgentRagSearchPath(),
                properties.getPolicySourcePath(),
                properties.getCommunityContentSearchPath(), properties.getCommunityContentModerationPath(),
                properties.getContractRenewalRecommendPath(), properties.getContractAnomalyDetectionPath(),
                properties.getRoomAvailabilitySearchPath(), properties.getCommonSpaceRecommendPath(),
                properties.getPaymentSummaryDocumentPath(), properties.getPaymentStatusSummaryPath(),
                properties.getPaymentOrderSuggestionPath(), properties.getPaymentOrderFormCreatePath(),
                properties.getRoomserviceStockMonitorPath(), properties.getComplainPriorityClassifyPath(),
                properties.getReviewInfoPath(), properties.getTourInfoPath(), properties.getCompanyInfoPath(),
                properties.getBuildingListPath(), properties.getMyContractPath(), properties.getMyReservationPath(),
                properties.getMyTourPath(), properties.getMyComplainPath())) {
            assertThat(paths.path(path).has("post")).as(path).isTrue();
        }
        assertThat(paths.path(properties.getPaymentOrderFormStatusPath() + "/{request_id}").has("get")).isTrue();
        assertThat(paths.path(properties.getPaymentOrderFormDownloadPath() + "/{file_name}").has("get")).isTrue();
    }

    @Test
    void contractRiskIgnoresCallerScoresAndHistoryEvenWhenThereAreNoContracts() {
        var contracts = mock(ContractRepository.class);
        var risk = new ContractAnomalyUseCase(gateway, contracts, Clock.system(SEOUL));
        var supplied = Map.<String, Object>of("user_id", "unrelated", "contractCount", 40,
                "pattern_score", 1.0, "items", List.of(Map.of("contract_st", "requested")));
        assertThatThrownBy(() -> risk.execute(AiGatewayRequest.builder().intent(CONTRACT_ANOMALY_DETECTION)
                .slots(supplied).build())).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        verifyNoInteractions(contracts);
        var result = risk.execute(request(CONTRACT_ANOMALY_DETECTION, supplied));
        verify(contracts).findTop30ByUser_UserIdOrderByCreatedAtDescContractIdDesc(USER);
        assertThat(result.getConfidence()).isEqualTo(0.35);
        assertThat(result.getMetadata()).containsEntry("action", "ALLOW");
    }

    @Test
    void structuredLookupsReturnSpringDataWithTheModelDisabled() {
        assertThat(gateway.execute(request(BUILDING_LIST, Map.of("items", List.of(
            Map.of("building_nm", "합성 건물 A"), Map.of("building_nm", "합성 건물 B")
        )))).getAnswer()).contains("합성 건물 A", "합성 건물 B");
        assertThat(gateway.execute(request(REVIEW_INFO, Map.of("sort_by", "like_count", "items", List.of(
            Map.of("title", "합성 후기", "building_nm", "한빛관", "room_no", 305, "rating", 4,
                "like_count", 2, "read_count", 0, "user_id", "hidden-author")
        )))).getAnswer()).contains("합성 후기", "한빛관 305호", "조회수: 0", "좋아요: 2").doesNotContain("hidden-author");
        assertThat(gateway.execute(request(TOUR_INFO, Map.of("items", List.of(
            Map.of("date", "2040-01-03", "start_time", "2040-01-03T10:00", "available", true)
        )))).getAnswer()).contains("2040-01-03 10:00 예약 가능");
        assertThat(gateway.execute(request(COMPANY_INFO, Map.of("company_info", Map.of("company_nm", "합성 회사"))))
            .getAnswer()).contains("합성 회사");
        assertThat(gateway.execute(request(MY_CONTRACT, Map.of("items", List.of(Map.of("contract_id", 91)))))
            .getAnswer()).contains("계약 #91");
        assertThat(gateway.execute(request(MY_RESERVATION, Map.of("items", List.of(Map.of("space_nm", "합성 회의실")))))
            .getAnswer()).contains("합성 회의실");
        assertThat(gateway.execute(request(MY_COMPLAIN, Map.of("items", List.of(Map.of("title", "합성 민원")))))
            .getAnswer()).contains("합성 민원");
    }

    @Test
    void tourCredentialsStayInSpringWhenTheLookupCrossesTheWire() {
        var tours = mock(TourReservationRepository.class);
        var attempts = mock(TourCredentialAttempts.class);
        var tour = mock(TourReservationEntity.class);
        when(tour.getTourSt()).thenReturn(TourStatus.requested);
        when(tour.getTourStartAt()).thenReturn(LocalDateTime.of(2040, 1, 3, 10, 0));
        var pinProtection = new TourPinProtection("v1:" + Base64.getEncoder().encodeToString(new byte[32]), "v1");
        var tokens = pinProtection.lookupTokens("01000000901", "7085");
        when(tours.findByCredentials("01000000901", "7085", tokens, null, PageRequest.of(0, 10)))
            .thenReturn(new PageImpl<>(List.of(tour)));
        var outbound = new AtomicReference<AiGatewayRequest>();
        var useCase = new MyTourUseCase(enriched -> {
            outbound.set(enriched);
            return gateway.execute(enriched);
        }, tours, attempts, pinProtection);

        var response = useCase.execute(request(MY_TOUR, Map.of("slots", Map.of(
            "tourTel", "010-0000-0901", "tour_pwd", "7085"
        ))));
        assertThat(response.getAnswer()).contains("2040-01-03T10:00");
        assertThat(response.getMetadata()).containsEntry("count", 1);
        assertThat(outbound.get().getSlots()).containsOnlyKeys("items");
        assertThat(json.valueToTree(outbound.get()).toString())
            .doesNotContain("01000000901", "010-0000-0901", "7085", tokens.getFirst());

        var missing = useCase.execute(request(MY_TOUR, Map.of("slots", Map.of("tourTel", "01000000901"))));
        assertThat(missing.getAnswer()).contains("전화번호와 비밀번호가 필요합니다");
        assertThat(outbound.get().getSlots()).containsOnlyKeys("guide");
        verify(attempts).check("010-0000-0901");

        doThrow(new BusinessException(ErrorCode.TOUR_CREDENTIAL_ATTEMPTS_EXCEEDED))
            .when(attempts).check("01000000901");
        assertThatThrownBy(() -> useCase.execute(request(MY_TOUR, Map.of(
            "tourTel", "01000000901", "tourPwd", "7085"
        )))).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.TOUR_CREDENTIAL_ATTEMPTS_EXCEEDED));
        assertThat(outbound.get().getSlots()).containsOnlyKeys("guide");
    }

    @Test
    void inspectionPhotosPreserveTheFirstAndUnchangedResultsAndIdentifyTheInvalidInput() throws Exception {
        var image = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        String png = Base64.getEncoder().encodeToString(output.toByteArray());
        var inspectionClient = new InspectionAiClient(new AiClientConfig().aiInspectionRestClient(client));

        var first = inspectionClient.compare(null, png, "room", 10);
        assertThat(first.isFirstInspection()).isTrue();
        assertThat(first.detectedIssues()).isEmpty();
        var unchanged = inspectionClient.compare(png, png, "room", 10);
        assertThat(unchanged.isFirstInspection()).isFalse();
        assertThat(unchanged.hasSignificantChange()).isFalse();
        assertThat(unchanged.changePercent()).isZero();

        assertThatThrownBy(() -> inspectionClient.compare(null, "cGhvdG8=", "room", 10))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_INVALID_IMAGE));
        assertThatThrownBy(() -> inspectionClient.compare("cGhvdG8=", png, "room", 10))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_INVALID_BASELINE));
    }

    @Test
    void springAndFastApiReturnTheSameRequestId() throws Exception {
        var incoming = new MockHttpServletRequest("GET", "/ai");
        var outgoing = new MockHttpServletResponse();
        incoming.addHeader(RequestIdFilter.HEADER, "wire-contract-trace");

        new RequestIdFilter().doFilter(incoming, outgoing, (request, response) -> {
            var fastApi = client.get().uri("/health").retrieve().toBodilessEntity();
            assertThat(fastApi.getHeaders().getFirst(RequestIdFilter.HEADER)).isEqualTo("wire-contract-trace");
        });
        assertThat(outgoing.getHeader(RequestIdFilter.HEADER)).isEqualTo("wire-contract-trace");
    }

    @Test
    void springSpaceSlotsAndEmptyCheckoutDateRoundTrip() {
        LocalDate lastContractDate = LocalDate.now(SEOUL).plusDays(7);
        var contracts = mock(ContractRepository.class);
        var spaces = mock(SpaceRepository.class);
        var building = mock(Building.class);
        var room = mock(Room.class);
        var contract = mock(Contract.class);
        var space = CommonSpace.builder().spaceId(71).spaceNm("예약 테스트 회의실").building(building)
                .spaceCapacity(4).build();
        when(building.getBuildingId()).thenReturn(3);
        when(room.getBuilding()).thenReturn(building);
        when(contract.getRoom()).thenReturn(room);
        when(spaces.findBySpaceIdAndBuilding_BuildingId(71, 3)).thenReturn(Optional.of(space));
        when(contracts.findSpaceBookingContract(USER, 3, lastContractDate)).thenReturn(Optional.of(contract));
        var reservations = mock(SpaceReservationRepository.class);
        var availability = new SpaceSlotAvailability(reservations, Clock.system(SEOUL));
        var useCase = new CommonSpaceRecommendUseCase(gateway, spaces, contracts, availability);

        var response = AiChatResponse.from(useCase.execute(request(COMMON_SPACE_RECOMMEND,
                Map.of("buildingId", 3, "spaceId", 71, "date", lastContractDate.toString()))));
        var list = json.valueToTree(response.getMetadata()).path("recommendations");
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).path("space_id").intValue()).isEqualTo(71);
        assertThat(LocalDateTime.parse(list.get(0).path("start_at").asText()).toLocalDate()).isEqualTo(lastContractDate);

        clearInvocations(reservations, spaces);
        var localStart = lastContractDate.atTime(8, 0);
        var utcStart = localStart.atZone(SEOUL).toInstant().toString();
        var offsetResponse = useCase.execute(request(COMMON_SPACE_RECOMMEND, Map.of(
                "buildingId", 3, "spaceId", 71, "srStartAt", utcStart,
                "srEndAt", localStart.plusHours(2).atZone(SEOUL).toOffsetDateTime().toString())));
        var suggestion = json.valueToTree(offsetResponse.getMetadata()).at("/recommendations/0");
        assertThat(suggestion.path("start_at").asText()).isEqualTo(localStart.toString());
        assertThat(suggestion.path("end_at").asText()).isEqualTo(localStart.plusHours(2).toString());
        verify(reservations).findActiveInDayRange(List.of(71),
                List.of(SpaceReservationStatus.cancelled, SpaceReservationStatus.ended), localStart, localStart.plusHours(4));

        clearInvocations(reservations, spaces);
        var noFixedSlot = useCase.execute(request(COMMON_SPACE_RECOMMEND, Map.of(
                "buildingId", 3, "date", lastContractDate.toString(), "usagePattern", "morning evening")));
        assertThat(noFixedSlot.getMetadata()).containsEntry("recommendations", List.of());
        verifyNoInteractions(reservations, spaces);

        var empty = AiChatResponse.from(useCase.execute(request(COMMON_SPACE_RECOMMEND,
                Map.of("buildingId", 3, "spaceId", 71, "date", lastContractDate.plusDays(1).toString()))));
        assertThat(empty.getMetadata()).containsEntry("recommendations", List.of());
    }

    @Test
    void legacySpaceOffsetsFollowSeoulMidnightOnTheFastApiSide() {
        LocalDate day = LocalDate.now(SEOUL).plusDays(7);
        Instant midnight = day.atStartOfDay(SEOUL).toInstant();
        var before = Map.of("spaceId", 72, "buildingId", 3, "startAt", midnight.minusSeconds(60).toString(),
                "endAt", midnight.plusSeconds(3600).toString());
        var after = Map.of("spaceId", 73, "buildingId", 3, "startAt", midnight.toString(),
                "endAt", midnight.plusSeconds(7200).toString());
        var response = gateway.execute(request(COMMON_SPACE_RECOMMEND,
                Map.of("buildingId", 3, "date", day.toString(), "items", List.of(before, after))));

        var list = json.valueToTree(response.getMetadata()).path("recommendations");
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).path("space_id").intValue()).isEqualTo(73);
        assertThat(Instant.parse(list.get(0).path("start_at").asText())).isEqualTo(midnight);
        assertThat(response.getAnswer()).contains(day + " 00:00", day + " 02:00");
    }

    @Test
    void springRoomCostsKeepZeroAndNullThroughFastApi() throws Exception {
        var room = RoomSummaryResponse.builder().roomId(73).roomSt(RoomStatus.available).roomType(RoomType.one_room).roomNo(302).buildingNm("테스트 건물")
                .rentPrice(BigDecimal.ZERO).manageFee(BigDecimal.ZERO).deposit(null)
                .parkingCapacity(2).floor(3).roomSize(new BigDecimal("22.20")).build();
        var rooms = mock(RoomService.class);
        when(rooms.searchPage(any(), any())).thenReturn(new PageImpl<>(List.of(room), PageRequest.of(0, 1), 44));
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var body = json.readValue("""
            {"rentPrice":0,"buildingNm":"테스트 건물","option":"주차 가능","minParkingCapacity":2,
             "floor":3,"minRoomSize":22.1,"maxRoomSize":22.3}
            """, org.myweb.uniplace.domain.ai.api.dto.request.RoomSearchRequest.class);
        var response = RoomSearchResponse.from(new RoomAvailabilityUseCase(gateway, rooms, buildings)
                .execute(request(ROOM_AVAILABILITY_SEARCH, json.convertValue(body, new tools.jackson.core.type.TypeReference<>() {}))));

        var recommendation = json.valueToTree(response.getRecommendations()).get(0);
        assertThat(recommendation.path("room_id").intValue()).isEqualTo(73);
        var serializedCosts = json.readTree(json.writeValueAsBytes(room.getRentalCosts()));
        assertThat(recommendation.path("rental_costs")).isEqualTo(serializedCosts);
        assertThat(response.getMessage()).contains("총 44개", "원룸", "3층", "22.2㎡", "월세 0원", "관리비 0원",
                "보증금 미정", "주차 가능", "반려동물 미정", "정원 미정");
        assertThat(json.valueToTree(response.getRentalCostsSource()).path("source").asText()).isEqualTo("rooms");
    }

    @Test
    void chatBudgetFiltersReachTheRoomQueryAndFastApi() throws Exception {
        var body = json.readValue("""
            {"intent":"ROOM_AVAILABILITY_SEARCH","slots":{
              "minRentPrice":0,"maxRentPrice":600000,"min_manage_fee":0,"maxManageFee":0,
              "minDeposit":50000,"max_deposit":100000,"items":[{"room_id":99}],"matchedRoomCount":99}}
            """, AiAgentChatbotRequest.class);
        var rooms = mock(RoomService.class);
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var match = RoomSummaryResponse.builder().roomId(71).roomSt(RoomStatus.available).rentPrice(new BigDecimal("600000"))
                .manageFee(BigDecimal.ZERO).deposit(new BigDecimal("100000")).build();
        var unknown = RoomSummaryResponse.builder().roomId(72).roomSt(RoomStatus.available).rentPrice(BigDecimal.ZERO)
                .manageFee(null).deposit(new BigDecimal("50000")).build();
        when(rooms.searchPage(any(), any())).thenAnswer(invocation -> {
            org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest query = invocation.getArgument(0);
            assertThat(query.getMinRentPrice()).isZero();
            assertThat(query.getMaxRentPrice()).isEqualByComparingTo("600000");
            assertThat(query.getMinManageFee()).isZero();
            assertThat(query.getMaxManageFee()).isZero();
            assertThat(query.getMinDeposit()).isEqualByComparingTo("50000");
            assertThat(query.getMaxDeposit()).isEqualByComparingTo("100000");
            return new PageImpl<>(List.of(match, unknown));
        });
        var useCase = new RoomAvailabilityUseCase(gateway, rooms, buildings);
        var controller = new AiController(useCase::execute, json, null, client, null);
        try {
            authenticate(USER, "tenant");
            var result = controller.agentChatbot(body).getData();
            var recommendations = json.valueToTree(result.getMetadata()).path("recommendations");
            assertThat(recommendations.size()).isOne();
            assertThat(recommendations.get(0).path("room_id").intValue()).isEqualTo(71);
            assertThat(result.getAnswer()).contains("총 1개", "관리비 0원", "보증금 50,000원 이상 100,000원 이하");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void chatUsesThePlannedTermToSelectRoomsBeforeAskingFastApi() throws Exception {
        var body = json.readValue("""
            {"intent":"ROOM_AVAILABILITY_SEARCH","slots":{
              "rentType":"monthly_rent","minRentMin":1,"maxRentMin":6,"maxRentPrice":530000}}
            """, AiAgentChatbotRequest.class);
        var rooms = mock(RoomService.class);
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var match = RoomSummaryResponse.builder().roomId(73).roomSt(RoomStatus.available)
                .rentType(RentType.monthly_rent).rentMin(6).rentPrice(new BigDecimal("530000"))
                .manageFee(BigDecimal.ZERO).build();
        when(rooms.searchPage(any(), any())).thenAnswer(invocation -> {
            org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest query = invocation.getArgument(0);
            assertThat(query.getRoomSt()).isEqualTo(RoomStatus.available);
            assertThat(query.getRentType()).isEqualTo(RentType.monthly_rent);
            assertThat(query.getMinRentMin()).isOne();
            assertThat(query.getMaxRentMin()).isEqualTo(6);
            assertThat(query.getMaxRentPrice()).isEqualByComparingTo("530000");
            return new PageImpl<>(List.of(match));
        }).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(gateway, rooms, buildings);
        var controller = new AiController(useCase::execute, json, null, client, null);
        try {
            authenticate(USER, "tenant");
            var result = controller.agentChatbot(body).getData();
            var recommendations = json.valueToTree(result.getMetadata()).path("recommendations");
            assertThat(recommendations.size()).isOne();
            assertThat(recommendations.get(0).path("room_id").intValue()).isEqualTo(73);
            assertThat(result.getAnswer()).contains("월세 530,000원", "관리비 0원");

            var empty = controller.agentChatbot(body).getData();
            var remaining = json.valueToTree(empty.getMetadata()).path("recommendations");
            assertThat(remaining.isArray()).isTrue();
            assertThat(remaining.size()).isZero();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void chatRoomPreferencesRejectChangedOrUnavailableCandidates() throws Exception {
        var body = json.readValue("""
            {"intent":"ROOM_AVAILABILITY_SEARCH","slots":{
              "buildingId":7,"room_no":305,"rentType":"stay","sun_direction":"s","petAllowedYn":"Y",
              "minRoomCapacity":2,"max_room_capacity":2,"minRoomSize":23.5,"maxRoomSize":24,
              "roomType":"two_room","minParkingCapacity":1,"maxRentPrice":600000}}
            """, AiAgentChatbotRequest.class);
        var rooms = mock(RoomService.class);
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var candidate = RoomSummaryResponse.builder().roomId(101).buildingId(7).roomNo(305)
                .buildingNm("테스트 지점").roomSt(RoomStatus.available).rentPrice(new BigDecimal("600000"))
                .rentType(RentType.stay).sunDirection(SunDirection.s).roomType(RoomType.two_room)
                .petAllowedYn(PetAllowedYn.Y).roomSize(new BigDecimal("23.50")).roomCapacity(2).parkingCapacity(1);
        when(rooms.searchPage(any(), any())).thenReturn(new PageImpl<>(List.of(
                candidate.build(), candidate.roomId(102).buildingId(8).build(),
                candidate.roomId(103).buildingId(7).roomSt(RoomStatus.contracted).build(),
                candidate.roomId(104).roomSt(null).build(),
                candidate.roomId(105).roomSt(RoomStatus.available).sunDirection(SunDirection.n).build())));
        var useCase = new RoomAvailabilityUseCase(gateway, rooms, buildings);
        var controller = new AiController(useCase::execute, json, null, client, null);
        try {
            authenticate(USER, "tenant");
            var result = controller.agentChatbot(body).getData();
            var recommendations = json.valueToTree(result.getMetadata()).path("recommendations");
            assertThat(recommendations.size()).isOne();
            assertThat(recommendations.get(0).path("room_id").intValue()).isEqualTo(101);
            assertThat(result.getAnswer()).contains("총 1개", "305호", "남향", "단기", "23.5㎡");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void legacyFlatRoomCostsStillProduceStructuredAmounts() {
        var legacy = Map.of("roomId", 74, "roomNo", 112, "buildingNm", "테스트 건물", "rentPrice", 0, "manageFee", 0);
        var response = RoomSearchResponse.from(gateway.execute(request(ROOM_AVAILABILITY_SEARCH,
                Map.of("rentPrice", 0, "items", List.of(legacy)))));
        JsonNode costs = json.valueToTree(response.getRecommendations()).get(0).path("rental_costs");
        assertThat(costs.path("rent").intValue()).isZero();
        assertThat(costs.path("managementFee").intValue()).isZero();
        assertThat(costs.path("refundableDeposit").isNull()).isTrue();
    }

    @Test
    void renewalUsesSeoulDateAndKeepsRentAboveTheIntegerRange() {
        var clock = Clock.fixed(Instant.parse("2030-02-02T15:00:00Z"), SEOUL);
        var endingToday = LocalDate.of(2030, 2, 3);
        var rent = new BigDecimal("2147483648");
        var building = Building.builder().buildingId(3).buildingNm("갱신 합성 건물").build();
        var occupied = Room.builder().roomId(61).building(building).build();
        var nearby = Room.builder().roomId(62).roomNo(202).building(building).rentPrice(rent.add(BigDecimal.ONE)).build();
        var contract = Contract.builder().room(occupied).contractEnd(endingToday).rentPrice(rent).build();
        var contracts = mock(ContractRepository.class);
        var rooms = mock(RoomRepository.class);
        when(contracts.findActiveContractsWithRoomAndBuilding(USER, ContractStatus.active, endingToday))
            .thenReturn(List.of(contract));
        when(rooms.findRenewalCandidates(3, 61, rent, rent.subtract(new BigDecimal("200000")),
            rent.add(new BigDecimal("200000")), PageRequest.of(0, 3))).thenReturn(List.of(nearby));

        var response = ContractRecommendResponse.from(new ContractRenewalRecommendUseCase(gateway, rooms, contracts, clock)
            .execute(request(CONTRACT_RENEWAL_RECOMMEND, Map.of("userId", "synthetic-other"))));
        assertThat(response.getMessage()).contains("오늘입니다. (D-0)", "월세 2,147,483,649원", "대비 +1원");
        var choice = json.valueToTree(response.getRecommendations()).get(0);
        assertThat(choice.path("room_id").intValue()).isEqualTo(62);
        assertThat(choice.path("rent_price").longValue()).isEqualTo(2147483649L);
        assertThat(choice.path("rent_difference").intValue()).isOne();
    }

    @Test
    void paymentStatusRendersStoredAmountsAndIgnoresClientSuppliedPaymentFacts() {
        var payments = mock(PaymentRepository.class);
        var charges = mock(MonthlyChargeRepository.class);
        var paidAt = LocalDateTime.of(2026, 12, 1, 0, 0);
        var payment = Payment.builder().paymentId(42).userId(USER).targetType("monthly_charge").targetId(75)
            .paymentSt("paid").paidAt(paidAt).totalPrice(new BigDecimal("2147483648"))
            .capturedPrice(BigDecimal.ZERO).build();
        when(payments.findByPaymentIdAndUserId(42, USER)).thenReturn(Optional.of(payment));
        var row = mock(MonthlyChargeRepository.BillingRow.class);
        when(row.getCharge()).thenReturn(MonthlyCharge.builder().chargeId(75).chargeType("rent")
                .billingDt("2026-11").chargeSt("paid").build());
        when(row.getPaymentDay()).thenReturn(31);
        when(charges.findOwnedCharges(List.of(75), USER)).thenReturn(List.of(row));

        var response = AiChatResponse.from(new PaymentStatusUseCase(gateway, payments, charges, paymentAmounts).execute(
            request(PAYMENT_STATUS_SUMMARY, Map.of("paymentId", 42, "userId", "synthetic-other",
                "chargeStatus", "overdue", "dueDate", "2020-01-01", "totalPrice", 1))));
        assertThat(response.getAnswer()).contains("조회월=2026-12", "결제상태=PAID", "실결제금액: 0원")
            .doesNotContain("연체", "2020-01-01");
        var status = json.valueToTree(response.getMetadata()).path("payment_status_summary");
        assertThat(status.path("payment_id").intValue()).isEqualTo(42);
        assertThat(status.path("payment_amounts")).isEqualTo(json.valueToTree(PaymentAmounts.from(payment, BigDecimal.ZERO)));
        assertThat(status.path("charge_status").asText()).isEqualTo("PAID");
        assertThat(status.path("due_text").asText()).isEqualTo("납부 완료");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void adminDocumentChatRequiresTheCurrentAdministrator() {
        var account = mock(User.class);
        when(account.canLogin()).thenReturn(true);
        when(account.getUserRole()).thenReturn(UserRole.admin);
        when(users.findById(USER)).thenReturn(Optional.of(account));
        var request = request(ADMIN_CHATBOT, Map.of());
        authenticate(USER, "admin");
        try {
            assertThat(gateway.execute(request).getAnswer()).contains("관리자 AI에게");
            when(account.getUserRole()).thenReturn(UserRole.tenant);
            assertThatThrownBy(() -> gateway.execute(request)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIPLACE_AI_CONTRACT_INTERNAL_TOKEN", matches = ".+")
    void springPaymentAmountsAndLegacyTotalPriceRoundTrip() {
        var payment = Payment.builder().paymentId(34).userId(USER).serviceGoodsId(1).currency("KRW")
                .targetType("monthly_charge").totalPrice(new BigDecimal("2147483648")).capturedPrice(BigDecimal.ZERO)
                .build();
        var payments = mock(PaymentRepository.class);
        when(payments.findByPaymentIdAndUserId(34, USER)).thenReturn(Optional.of(payment));
        var useCase = new PaymentSummaryUseCase(gateway, payments, mock(ServiceGoodsRepository.class), paymentAmounts);
        var account = mock(User.class);
        when(account.canLogin()).thenReturn(true);
        when(users.findById(USER)).thenReturn(Optional.of(account));
        var legacyRequest = request(PAYMENT_SUMMARY_DOCUMENT, Map.of("totalPrice", 0));
        assertThatThrownBy(() -> gateway.execute(legacyRequest)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        authenticate(USER, "tenant");
        try {
            var response = PaymentSummaryResponse.from(useCase.execute(request(PAYMENT_SUMMARY_DOCUMENT,
                    Map.of("paymentId", 34, "totalPrice", 1))));
            JsonNode amounts = json.valueToTree(response.getPaymentAmounts());
            assertThat(amounts).isEqualTo(json.valueToTree(PaymentAmounts.from(payment, BigDecimal.ZERO)));
            assertThat(response.getSummary()).contains("요청 금액: 2,147,483,648원", "실결제금액: 0원");
            assertThat(json.valueToTree(response.getPaymentSource()).path("source").asText()).isEqualTo("payment");

            var legacy = PaymentSummaryResponse.from(gateway.execute(legacyRequest));
            var legacyAmounts = json.valueToTree(legacy.getPaymentAmounts());
            assertThat(legacyAmounts.path("requested").asText()).isEqualTo("0");
            assertThat(legacyAmounts.path("captured").isNull()).isTrue();
            assertThat(legacyAmounts.has("refunded")).isFalse();
            assertThat(legacy.getSummary()).contains("요청 금액: 0원", "실결제금액: -");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private AiGatewayRequest request(AiIntent intent, Map<String, Object> slots) {
        return AiGatewayRequest.builder().intent(intent).userId(USER).slots(slots).build();
    }
}
