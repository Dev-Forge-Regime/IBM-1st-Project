package org.myweb.uniplace.domain.payment.application;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.notification.api.dto.response.NotificationResponse;
import org.myweb.uniplace.domain.notification.domain.entity.Notification;
import org.myweb.uniplace.domain.payment.api.PaymentCallbackController;
import org.myweb.uniplace.domain.payment.application.gateway.exception.PaymentGatewayException;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayProperties;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoOrderRequest;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayProperties;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverHistoryByPaymentRequest;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossClient;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossProperties;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.exception.GlobalExceptionHandler;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class PaymentErrorPrivacyTest {
    @ParameterizedTest
    @ValueSource(strings = {"KAKAO", "NAVER", "TOSS"})
    void rejectedRequestsKeepOnlyDiagnosticMetadata(String provider, CapturedOutput output) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] body = "{\"account\":\"fixture-holder\",\"token\":\"fixture-token\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(422, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var ignored = MDC.putCloseable(RequestIdFilter.MDC_KEY, "fixture-request")) {
            var failure = assertThrows(PaymentGatewayException.class, () -> lookup(provider, base));
            var response = new GlobalExceptionHandler().handlePaymentGateway(failure);
            assertThat(output.getAll()).doesNotContain("fixture-holder", "fixture-token", "fixture-secret", "fixture-payment");
            assertThat(output.getAll()).contains("provider=" + provider, "422", "request_id=fixture-request");
            assertThat(response.getStatusCode().value()).isEqualTo(502);
            assertThat(response.getBody().getErrorCode()).isEqualTo("PAYMENT_502");
            assertThat(response.getBody().getMessage()).isEqualTo(ErrorCode.PAYMENT_GATEWAY_ERROR.getMessage());
        } finally {
            server.stop(0);
        }
    }

    private static void lookup(String provider, String base) {
        switch (provider) {
            case "KAKAO" -> {
                var properties = new KakaoPayProperties();
                properties.setBase_url(base);
                properties.setSecret_key("fixture-secret");
                new KakaoPayClient(properties).order(KakaoOrderRequest.builder().tid("fixture-payment").build());
            }
            case "NAVER" -> {
                var properties = new NaverPayProperties();
                properties.setApi_base_url(base);
                properties.setPartner_id("fixture-partner");
                properties.setApi_version("v1");
                properties.setClient_secret("fixture-secret");
                new NaverPayClient(properties).getHistoryByPaymentId("fixture-payment",
                        NaverHistoryByPaymentRequest.builder().pageNumber(1).build());
            }
            case "TOSS" -> {
                var properties = new TossProperties();
                properties.setApi_base_url(base);
                properties.setSecret_key("fixture-secret");
                new TossClient(properties).getByPaymentKey("fixture-payment");
            }
            default -> throw new AssertionError(provider);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAY_FAIL", "PAY_BATCH_FAIL"})
    void oldFailureNoticesKeepThePaymentNumberWithoutTheExternalReason(String code) {
        var row = Notification.builder().code(code).senderId("fixture-account")
                .message("paymentId=123, reason=fixture-secret").build();
        var notice = NotificationResponse.from(row);
        assertThat(notice.getTargetId()).isEqualTo(123);
        assertThat(notice.getSenderId()).isNull();
        assertThat(notice.getMessage()).contains("결제").doesNotContain("fixture-secret");
    }

    @Test
    void callbackDoesNotLogExternalReferencesOrErrorDetails(CapturedOutput output) {
        var payments = mock(PaymentService.class);
        when(payments.approveFromCallback(any())).thenThrow(new IllegalStateException("fixture-details"));
        var controller = new PaymentCallbackController(payments, new ObjectMapper(), mock(PaymentRepository.class),
                mock(MonthlyChargeRepository.class));
        var request = new MockHttpServletRequest();
        var result = controller.approval(request, "toss", 123, "fixture-merchant", null, null,
                "fixture-key", "fixture-token", null, null);
        assertThat(result.getHeaders().getLocation().toString()).endsWith("?payment=fail");
        controller.cancel(request, "fixture-provider", 123, "fixture-merchant");
        assertThat(output.getAll()).contains("pid=123", "APPROVAL_FAIL")
                .doesNotContain("fixture-merchant", "fixture-details", "fixture-provider", "fixture-key", "fixture-token");
    }
}
