package org.myweb.uniplace.domain.payment.api;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.payment.api.MyPaymentStatementController.Selection;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentPage.MonthlyTotal;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.domain.payment.application.query.MonthlyStatementReader;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class MyPaymentStatementControllerTest {
    private final MonthlyStatementReader reader = mock(MonthlyStatementReader.class);
    private final AiGateway gateway = mock(AiGateway.class);
    private final MyPaymentStatementController controller = new MyPaymentStatementController(reader, gateway);
    private final AuthUser owner = new AuthUser("fixture", "tenant");
    private final Selection selection = new Selection("2026-12", "order");

    private void snapshot() {
        var row = new MonthlyStatementReader.Row(42, "order", "paid", LocalDateTime.of(2026, 12, 1, 0, 0),
                null, new PaymentAmounts("KRW", "major", "10000", "10000", "3500"), "6500");
        when(reader.read("fixture", YearMonth.of(2026, 12), "order")).thenReturn(
                new MonthlyStatementReader.Statement(List.of(row), List.of(new MonthlyTotal("KRW", "10000", "3500", "6500", 0))));
    }

    @Test
    void sendsOnlyTheOwnedSnapshotAndReturnsItsPrivateLink() {
        snapshot();
        String link = "/api/files/123/download";
        when(gateway.execute(any())).thenReturn(AiGatewayResponse.builder().metadata(
                Map.of("month", "2026-12", "payment_count", 1, "download_url", link)).build());
        assertThat(controller.create(owner, selection).getData())
                .isEqualTo(new MyPaymentStatementController.Download("2026-12", 1, link));
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getUserId()).isEqualTo("fixture");
        assertThat(sent.getValue().getIntent()).isEqualTo(AiIntent.PAYMENT_MONTHLY_STATEMENT);
        var slots = new ObjectMapper().valueToTree(sent.getValue().getSlots());
        assertThat(slots.propertyNames()).containsExactlyInAnyOrder("month", "targetType", "payments", "totals");
        var row = slots.path("payments").get(0);
        assertThat(row.propertyNames()).containsExactlyInAnyOrder(
                "paymentId", "targetType", "paymentSt", "paidAt", "createdAt", "paymentAmounts", "netPaid");
        assertThat(row.path("paymentAmounts").propertyNames())
                .containsExactlyInAnyOrder("currency", "unit", "requested", "captured", "refunded");
        assertThat(row.path("netPaid").asText()).isEqualTo("6500");
    }

    @Test
    void rejectsGuestsAndInvalidSelectionsBeforeReadingPayments() {
        rejected(null, selection, ErrorCode.UNAUTHORIZED);
        rejected(new AuthUser("fixture", "guest"), selection, ErrorCode.FORBIDDEN);
        rejected(owner, new Selection(null, null), ErrorCode.BAD_REQUEST);
        rejected(owner, new Selection("2026-13", null), ErrorCode.BAD_REQUEST);
        rejected(owner, new Selection("2026-12-01", null), ErrorCode.BAD_REQUEST);
        rejected(owner, new Selection("2026-12", "unknown"), ErrorCode.BAD_REQUEST);
        verifyNoInteractions(reader, gateway);
    }

    @Test
    void neverReturnsAnUnrelatedOrIncompleteDocument() {
        snapshot();
        for (var metadata : List.<Map<String, Object>>of(
                Map.of(), Map.of("month", "2026-11", "payment_count", 1, "download_url", "/api/files/1/download"),
                Map.of("month", "2026-12", "payment_count", 2, "download_url", "/api/files/1/download"),
                Map.of("month", "2026-12", "payment_count", 1, "download_url", "https://example.invalid/file"))) {
            when(gateway.execute(any())).thenReturn(AiGatewayResponse.builder().metadata(metadata).build());
            rejected(owner, selection, ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
    }

    @Test
    void rejectsAnOversizedMonthInsteadOfReturningTheFirstPage() {
        var payments = mock(PaymentRepository.class);
        var amounts = mock(PaymentAmountReader.class);
        var month = YearMonth.of(2026, 12);
        var start = month.atDay(1).atStartOfDay();
        var page = PageRequest.of(0, 2000);
        when(payments.findOwnedHistory("fixture", null, null, start, start.plusMonths(1), page))
                .thenReturn(new PageImpl<>(List.of(Payment.builder().build()), page, 2001));
        assertThatThrownBy(() -> new MonthlyStatementReader(payments, amounts).read("fixture", month, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_STATEMENT_TOO_LARGE));
        verifyNoInteractions(amounts);
    }

    private void rejected(AuthUser user, Selection input, ErrorCode expected) {
        assertThatThrownBy(() -> controller.create(user, input))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }
}
