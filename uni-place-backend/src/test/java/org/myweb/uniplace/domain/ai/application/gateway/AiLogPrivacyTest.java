package org.myweb.uniplace.domain.ai.application.gateway;

import tools.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.myweb.uniplace.domain.ai.application.AiIntentRouter;
import org.myweb.uniplace.domain.ai.application.AiOrchestratorServiceImpl;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.tool.AiToolExecutor;
import org.myweb.uniplace.domain.ai.application.tool.AiToolRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.ai.exception.AiServiceException;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.exception.GlobalExceptionHandler;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(OutputCaptureExtension.class)
class AiLogPrivacyTest {

    @Test
    void retainsGatewayDiagnosticsWithoutCopyingUpstreamPayload(CapturedOutput output) {
        var properties = new AiGatewayProperties();
        properties.setBaseUrl("http://ai.invalid");
        var builder = RestClient.builder().baseUrl(properties.getBaseUrl());
        var upstream = MockRestServiceServer.bindTo(builder).build();
        upstream.expect(requestTo(properties.getBaseUrl() + properties.getGeneralQaPath()))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("synthetic-upstream-document"));
        var client = builder.build();
        var gateway = new AiGatewayImpl(client, client, properties, mock(UserRepository.class), "");
        var request = AiGatewayRequest.builder().intent(AiIntent.GENERAL_QA)
            .userId("synthetic-account").prompt("synthetic-prompt").build();

        try (var ignored = MDC.putCloseable(RequestIdFilter.MDC_KEY, "synthetic-trace")) {
            assertThatThrownBy(() -> gateway.execute(request)).isInstanceOfSatisfying(AiServiceException.class, failure -> {
                assertThat(failure.getReason()).isEqualTo(AiServiceException.Reason.UPSTREAM_HTTP);
                assertThat(failure.getCause()).isNull();
                var error = new GlobalExceptionHandler().handleAiServiceException(failure);
                assertThat(error.getBody().getMessage()).isEqualTo(ErrorCode.INTERNAL_ERROR.getMessage());

                var router = mock(AiIntentRouter.class);
                when(router.route(request)).thenThrow(failure);
                var fallback = new AiOrchestratorServiceImpl(router).handle(request);
                assertThat(fallback.getMetadata()).containsEntry("retryable", true);
            });
        }

        upstream.verify();
        assertThat(output.getAll()).contains("request_id=synthetic-trace", "upstream_status=502", "AI_FAIL_SOFT")
            .doesNotContain("synthetic-upstream-document", "synthetic-account", "synthetic-prompt");
    }

    @Test
    void keepsJdbcFailureTypeWithoutLoggingSqlOrExceptionText(CapturedOutput output) {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString())).thenThrow(
            new DataAccessResourceFailureException("synthetic-sql-error"));
        var tools = new AiToolExecutor(jdbc, null, null, null, null, null);
        var request = new ObjectMapper().convertValue(Map.of(
            "tool", "query_database", "userId", "synthetic-account",
            "args", Map.of("sql", "SELECT building_nm FROM building WHERE building_nm = 'synthetic-sql-value'")
        ), AiToolRequest.class);

        try (var ignored = MDC.putCloseable(RequestIdFilter.MDC_KEY, "synthetic-tool-trace")) {
            assertThat(tools.execute(request).isSuccess()).isFalse();
        }
        assertThat(output.getAll()).contains("Tool execution failed type=DataAccessResourceFailureException",
                "request_id=synthetic-tool-trace")
            .doesNotContain("synthetic-sql-value", "synthetic-sql-error", "synthetic-account");
    }
}
