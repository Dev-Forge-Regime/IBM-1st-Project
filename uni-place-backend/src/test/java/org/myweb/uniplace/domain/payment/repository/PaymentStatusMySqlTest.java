package org.myweb.uniplace.domain.payment.repository;

import java.util.Map;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.usecase.PaymentStatusUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.api.MyPaymentController;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentResponse;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({PaymentStatusUseCase.class, PaymentAmountReader.class})
@Testcontainers(disabledWithoutDocker = true)
class PaymentStatusMySqlTest {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final String OWNER = "summary-fixture-owner";
    private static final String OTHER = "summary-fixture-other";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentStatusUseCase summary;
    @Autowired private PaymentRepository payments;
    @Autowired private PaymentAmountReader amounts;
    @MockitoBean private AiGateway gateway;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void addAccounts() {
        jdbc.update("""
            INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
            VALUES (?, 'Owner', 'summary-owner@example.invalid', 'fixture', '2000-01-01', '01000000991', 'tenant'),
                   (?, 'Other', 'summary-other@example.invalid', 'fixture', '2000-01-01', '01000000992', 'tenant')
            """, OWNER, OTHER);
    }

    @Test
    void findsTheLatestOwnedPendingPaymentWithinTheRequestedCalendarMonth() {
        addPayment(910001, OWNER, "order", 1, "pending", "2040-12-01 00:00:00");
        addPayment(910002, OWNER, "order", 2, "pending", "2040-12-31 23:59:59");
        addPayment(910003, OWNER, "order", 3, "pending", "2041-01-01 00:00:00");
        addPayment(910004, OTHER, "order", 4, "pending", "2040-12-31 23:59:59");

        summary.execute(request(OWNER, Map.of("slots", Map.of(
            "billing_month", "2040-12", "payment_st", "pending", "userId", OTHER
        ))));

        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getSlots()).containsEntry("paymentId", 910002)
            .containsEntry("billingMonth", "2040-12").containsEntry("paymentSt", "pending");
        assertThat(sent.getValue().getSlots().get("paymentAmounts"))
            .isEqualTo(new PaymentAmounts("KRW", "major", "2147483648", "0", "0"));

        var history = new MyPaymentController(amounts, payments, mock(OrderRepository.class));
        var owner = new AuthUser(OWNER, "tenant");
        var firstPage = history.getMyPayments(owner, "order", 2040, 12, 1, 1).getData();
        assertThat(firstPage.totalElements()).isEqualTo(2);
        assertThat(firstPage.content()).extracting(MyPaymentResponse::getPaymentId).containsExactly(910002);
        assertThat(history.getMyPayments(owner, "order", 2040, 12, 2, 1).getData().content())
            .extracting(MyPaymentResponse::getPaymentId).containsExactly(910001);
    }

    @Test
    void refusesMissingIdentityForeignIdsAndMalformedDatesBeforeCallingAi() {
        addPayment(910004, OTHER, "order", 4, "paid", "2040-12-31 23:59:59");
        assertRejected(null, Map.of("userId", OTHER, "paymentId", 910004), ErrorCode.UNAUTHORIZED);
        assertRejected(OWNER, Map.of("userId", OTHER, "paymentId", 910004), ErrorCode.PAYMENT_NOT_FOUND);
        assertRejected(OWNER, Map.of("billingMonth", "2040-13"), ErrorCode.BAD_REQUEST);
        verifyNoInteractions(gateway);
    }

    @Test
    void readsTheChargeStatusOnlyWhenTheLinkedContractBelongsToTheCaller() {
        jdbc.update("""
            INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                                  lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
            SELECT 910010, ?, room_id, '2040-01-01', '2040-12-31', 200, 15,
                   'fixture', '000', 'fixture', 'fixture' FROM rooms ORDER BY room_id LIMIT 1
            """, OTHER);
        jdbc.update("""
            INSERT INTO monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            VALUES (910011, 910010, 'rent', '2040-12', 200, 'overdue')
            """);
        addPayment(910012, OWNER, "monthly_charge", 910011, "cancelled", "2040-12-01 00:00:00");
        addPayment(910013, OTHER, "monthly_charge", 910011, "cancelled", "2040-12-02 00:00:00");

        summary.execute(request(OWNER, Map.of("paymentId", 910012)));
        summary.execute(request(OTHER, Map.of("paymentId", 910013)));

        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway, times(2)).execute(sent.capture());
        assertThat(sent.getAllValues()).extracting(value -> value.getSlots().get("chargeStatus"))
            .containsExactly("UNKNOWN", "overdue");
    }

    @Test
    void historyAndStatusReadOnlyConfirmedRefundsAndPreserveUnknownAmounts() {
        addPayment(911001, OWNER, "order", 1, "paid", "2041-03-01 00:00:00");
        addPayment(911002, OWNER, "order", 2, "paid", "2041-03-02 00:00:00");
        addPayment(911003, OWNER, "order", 3, "cancelled", "2041-03-03 00:00:00");
        addPayment(911004, OWNER, "order", 4, "paid", "2041-03-04 00:00:00");
        addPayment(911005, OTHER, "order", 5, "paid", "2041-03-05 00:00:00");
        jdbc.update("update payment set captured_price=10000 where payment_id between 911001 and 911005");
        jdbc.update("""
            insert into payment_refund (payment_id, refund_price, refund_st) values
            (911001,3000,'done'),(911001,2000,'done'),(911001,4000,'requested'),(911001,1000,'failed'),
            (911002,1000,'done'),(911002,null,'done'),(911005,9000,'done')
            """);
        var history = new MyPaymentController(amounts, payments, mock(OrderRepository.class));
        var owner = new AuthUser(OWNER, "tenant");
        var page = history.getMyPayments(owner, "order", 2041, 3, 1, 10).getData();
        assertThat(page.content()).extracting(p -> p.getPaymentAmounts().refunded())
            .containsExactly("0", null, null, "5000");
        var detail = history.getMyPaymentDetail(owner, 911001).getData().getPaymentAmounts();
        assertThat(detail.captured()).isEqualTo("10000");
        assertThat(detail.refunded()).isEqualTo("5000");
        summary.execute(request(OWNER, Map.of("paymentId", 911001, "refunded", "9000")));
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getSlots()).containsEntry("paymentAmounts", detail);
        assertThatThrownBy(() -> history.getMyPaymentDetail(owner, 911005))
            .isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private void assertRejected(String user, Map<String, Object> slots, ErrorCode expected) {
        assertThatThrownBy(() -> summary.execute(request(user, slots)))
            .isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(expected));
    }

    private void addPayment(int id, String user, String targetType, int targetId, String status, String created) {
        jdbc.update("""
            INSERT INTO payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                 captured_price, provider, merchant_uid, payment_st, created_at)
            SELECT ?, ?, service_goods_id, ?, ?, 2147483648, 0, 'fixture', ?, ?, ?
            FROM service_goods ORDER BY service_goods_id LIMIT 1
            """, id, user, targetType, targetId, "synthetic-merchant-" + id, status, created);
    }

    private AiGatewayRequest request(String user, Map<String, Object> slots) {
        return AiGatewayRequest.builder().intent(AiIntent.PAYMENT_STATUS_SUMMARY).userId(user).slots(slots).build();
    }
}
