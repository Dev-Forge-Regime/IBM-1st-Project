package org.myweb.uniplace.domain.ai.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentResponse;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.repository.ServiceGoodsRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PaymentSummaryUseCaseTest {
    private final AiGateway gateway = mock(AiGateway.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PaymentSummaryUseCase summary = new PaymentSummaryUseCase(
            gateway, payments, mock(ServiceGoodsRepository.class));
    private final ObjectMapper json = new ObjectMapper();

    @Test void paymentHistoryAndAiReceiveTheSameExactAmounts() {
        var payment = Payment.builder().paymentId(34).userId("tenant").serviceGoodsId(1)
                .targetType("monthly_charge").currency("KRW")
                .totalPrice(new BigDecimal("2147483648")).capturedPrice(BigDecimal.ZERO).build();
        when(payments.findByPaymentIdAndUserId(34, "tenant")).thenReturn(Optional.of(payment));

        summary.execute(request("tenant", Map.of("paymentId", 34, "totalPrice", 5, "total_price", 6)));

        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        var slots = json.valueToTree(sent.getValue().getSlots());
        var amounts = json.valueToTree(MyPaymentResponse.from(payment).getPaymentAmounts());
        assertThat(slots.get("payment_amounts")).isEqualTo(amounts);
        assertThat(amounts.get("requested").asText()).isEqualTo("2147483648");
        assertThat(amounts.get("captured").asText()).isEqualTo("0");
        assertThat(amounts.get("unit").asText()).isEqualTo("major");
        assertThat(slots.get("total_price").longValue()).isEqualTo(2147483648L);
        assertThat(slots.has("totalPrice")).isFalse();
        var source = slots.get("payment_source");
        assertThat(source.get("source").asText()).isEqualTo("payment");
        assertThat(Instant.parse(source.get("as_of").asText())).isBeforeOrEqualTo(Instant.now());
    }

    @Test void rejectsMissingIdentityAndDoesNotSubstituteAnotherMonth() {
        assertThatThrownBy(() -> summary.execute(request(null, Map.of("userId", "tenant", "paymentId", 34))))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        when(payments.findAllByUserIdOrderByPaymentIdDesc("tenant"))
                .thenReturn(List.of(Payment.builder().paymentId(34).build()));
        assertThatThrownBy(() -> summary.execute(request("tenant", Map.of("month", "2026-12"))))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_NOT_FOUND));
        verifyNoInteractions(gateway);
    }

    private AiGatewayRequest request(String userId, Map<String, Object> slots) {
        return AiGatewayRequest.builder().intent(AiIntent.PAYMENT_SUMMARY_DOCUMENT)
                .userId(userId).slots(slots).build();
    }
}
