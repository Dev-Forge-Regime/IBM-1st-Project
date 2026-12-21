package org.myweb.uniplace.domain.ai.application.usecase;

import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.api.dto.request.PaymentSummaryRequest;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.ServiceGoods;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.repository.ServiceGoodsRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PaymentSummaryUseCaseTest {
    private final AiGateway gateway = mock(AiGateway.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final ServiceGoodsRepository goods = mock(ServiceGoodsRepository.class);
    private final PaymentSummaryUseCase summary = new PaymentSummaryUseCase(gateway, payments, goods,
            new PaymentAmountReader(mock(PaymentRefundRepository.class)));
    private final ObjectMapper json = new ObjectMapper();

    @Test void paymentHistoryAndAiReceiveTheSameExactAmounts() throws Exception {
        var payment = Payment.builder().paymentId(34).userId("tenant").serviceGoodsId(1)
                .targetType("monthly_charge").currency("KRW")
                .totalPrice(new BigDecimal("2147483648")).capturedPrice(BigDecimal.ZERO).build();
        when(payments.findByPaymentIdAndUserId(34, "tenant")).thenReturn(Optional.of(payment));
        when(goods.findById(1)).thenReturn(Optional.of(ServiceGoods.builder().serviceGoodsNm("테스트 결제").build()));

        var legacy = json.readValue("{\"paymentId\":34,\"totalPrice\":2147483649}", PaymentSummaryRequest.class);
        summary.execute(request("tenant", Map.of("paymentId", legacy.getPaymentId(), "totalPrice", legacy.getTotalPrice(), "total_price", 6,
                "items", List.of(Map.of("name", "unrelated")), "supplier_name", "unverified")));

        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        var slots = json.valueToTree(sent.getValue().getSlots());
        var amounts = json.valueToTree(PaymentAmounts.from(payment, BigDecimal.ZERO));
        assertThat(slots.get("payment_amounts")).isEqualTo(amounts);
        assertThat(amounts.get("requested").asText()).isEqualTo("2147483648");
        assertThat(amounts.get("captured").asText()).isEqualTo("0");
        assertThat(amounts.get("refunded").asText()).isEqualTo("0");
        assertThat(amounts.get("unit").asText()).isEqualTo("major");
        assertThat(slots.get("total_price").longValue()).isEqualTo(2147483648L);
        assertThat(slots.has("totalPrice")).isFalse();
        assertThat(slots.has("items")).isFalse();
        assertThat(slots.has("supplier_name")).isFalse();
        assertThat(slots.get("service_goods_nm").asText()).isEqualTo("테스트 결제");
        verify(payments, never()).findAllByUserIdOrderByPaymentIdDesc("tenant");
        var source = slots.get("payment_source");
        assertThat(source.get("source").asText()).isEqualTo("payment");
        assertThat(Instant.parse(source.get("as_of").asText())).isBeforeOrEqualTo(Instant.now());
    }

    @Test void invalidPaymentIdCannotFallBackToARecentPayment() {
        assertThatThrownBy(() -> summary.execute(request("tenant", Map.of("paymentId", "bad-id"))))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verifyNoInteractions(payments, gateway);
    }

    @Test void rejectsMissingIdentityAndDoesNotSubstituteAnotherMonth() {
        assertThatThrownBy(() -> summary.execute(request(null, Map.of("userId", "tenant", "paymentId", 34))))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        when(payments.findOwnedHistory("tenant", null, null, LocalDateTime.parse("2026-12-01T00:00"),
                LocalDateTime.parse("2027-01-01T00:00"), PageRequest.of(0, 1))).thenReturn(Page.empty());
        assertThatThrownBy(() -> summary.execute(request("tenant", Map.of("month", "2026-12"))))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_NOT_FOUND));
        verifyNoInteractions(gateway);
    }

    @Test void monthlyExportUsesTheOwnedHistoryWindowAndKeepsAnUnpaidDateEmpty() {
        var start = LocalDateTime.parse("2026-12-01T00:00");
        var pending = Payment.builder().paymentId(42).userId("tenant").serviceGoodsId(1).currency("KRW")
                .paymentSt("pending").createdAt(start).totalPrice(BigDecimal.ZERO).build();
        when(payments.findOwnedHistory("tenant", null, null, start, start.plusMonths(1), PageRequest.of(0, 1)))
                .thenReturn(new PageImpl<>(List.of(pending)));
        summary.execute(request("tenant", Map.of("month", "2026-12")));
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getSlots()).containsEntry("payment_id", 42).containsEntry("month", "2026-12")
                .containsEntry("paid_at", null).containsEntry("payment_st", "pending");
        verify(payments, never()).findAllByUserIdOrderByPaymentIdDesc("tenant");
    }

    private AiGatewayRequest request(String userId, Map<String, Object> slots) {
        return AiGatewayRequest.builder().intent(AiIntent.PAYMENT_SUMMARY_DOCUMENT)
                .userId(userId).slots(slots).build();
    }
}
