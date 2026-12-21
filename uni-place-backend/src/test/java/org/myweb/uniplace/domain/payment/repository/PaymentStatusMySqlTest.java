package org.myweb.uniplace.domain.payment.repository;

import java.util.Map;
import java.time.YearMonth;
import org.myweb.uniplace.domain.payment.application.query.MonthlyStatementReader;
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
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentPage.MonthlyTotal;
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
@Import({PaymentStatusUseCase.class, PaymentAmountReader.class, MonthlyStatementReader.class})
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
    @Autowired private MonthlyStatementReader statements;
    @Autowired private OrderRepository orders;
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
        assertThat(sent.getAllValues().getFirst().getSlots()).doesNotContainKeys("dueDate", "chargeSchedule");
        assertThat(sent.getValue().getSlots()).containsEntry("dueDate", "2040-12-15");
    }

    @Test
    void rentBatchesUseEveryOwnedMonthAndIgnoreClientDeadlines() {
        jdbc.update("""
            insert into contract (contract_id,user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                  lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            select 910020, ?, room_id, '2040-02-01','2040-03-31',200,31,'fixture','000','fixture','fixture'
            from rooms order by room_id limit 1
            """, OWNER);
        jdbc.update("""
            insert into monthly_charge (charge_id,contract_id,charge_type,billing_dt,price,charge_st)
            values (910021,910020,'rent','2040-03',200,'unpaid'), (910022,910020,'rent','2040-02',200,'paid')
            """);
        addPayment(910023, OWNER, "monthly_charge", 910021, "cancelled", "2040-01-01 00:00:00");
        addPayment(910024, OWNER, "monthly_charge", 910021, "ready", "2040-01-02 00:00:00");
        jdbc.update("update payment set idempotency_key='MCB:NAVER~42:910021,910022' where payment_id=910023");
        jdbc.update("update payment set idempotency_key='MCB:NAVER:910021,999999' where payment_id=910024");
        summary.execute(request(OWNER, Map.of("paymentId", 910023, "dueDate", "2000-01-01", "chargeSchedule", "fake")));
        summary.execute(request(OWNER, Map.of("paymentId", 910024, "chargeStatus", "paid")));
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway, times(2)).execute(sent.capture());
        assertThat(sent.getAllValues().getFirst().getSlots())
            .containsEntry("billingMonth", "2040-01").containsEntry("chargeStatus", "UNKNOWN")
            .doesNotContainKey("dueDate").containsEntry("chargeSchedule", java.util.List.of(
                Map.of("billingMonth", "2040-02", "chargeStatus", "paid", "dueDate", "2040-02-29"),
                Map.of("billingMonth", "2040-03", "chargeStatus", "unpaid", "dueDate", "2040-03-31")));
        assertThat(sent.getValue().getSlots()).containsEntry("chargeStatus", "UNKNOWN")
            .doesNotContainKeys("dueDate", "chargeSchedule");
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
        assertThat(page.content()).extracting(MyPaymentResponse::getNetPaid)
            .containsExactly("10000", null, null, "5000");
        assertThat(page.monthlyTotals()).containsExactly(new MonthlyTotal("KRW", "40000", null, null, 2));
        assertThat(history.getMyPaymentDetail(owner, 911001).getData().getNetPaid()).isEqualTo("5000");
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

    @Test
    void totalsCoverAllOwnedPagesUsingThePaymentMonthAndSelectedTypePerCurrency() {
        addPayment(912001, OWNER, "order", 1, "paid", "2041-11-30 23:59:59");
        addPayment(912002, OWNER, "order", 2, "cancelled", "2041-12-31 23:59:59");
        addPayment(912003, OWNER, "order", 3, "paid", "2041-12-31 23:59:59");
        addPayment(912004, OWNER, "order", 4, "paid", "2041-12-12 12:00:00");
        addPayment(912005, OWNER, "monthly_charge", 5, "paid", "2041-12-12 12:00:00");
        addPayment(912006, OTHER, "order", 6, "paid", "2041-12-12 12:00:00");
        jdbc.update("update payment set captured_price=10000 where payment_id between 912001 and 912006");
        jdbc.update("update payment set paid_at='2041-12-01 00:00:00' where payment_id=912001");
        jdbc.update("update payment set paid_at='2042-01-01 00:00:00' where payment_id=912003");
        jdbc.update("update payment set currency='USD', captured_price=25 where payment_id=912004");
        jdbc.update("""
            insert into payment_refund (payment_id, refund_price, refund_st) values
            (912001,1500,'done'), (912001,500,'done'), (912001,3000,'requested'), (912001,1000,'failed'),
            (912002,10000,'done'), (912004,5,'done'), (912006,9000,'done')
            """);
        var history = new MyPaymentController(amounts, payments, mock(OrderRepository.class));
        var owner = new AuthUser(OWNER, "tenant");
        var usd = new MonthlyTotal("USD", "25", "5", "20", 0);
        for (int number = 1; number <= 3; number++) {
            var page = history.getMyPayments(owner, "order", 2041, 12, number, 1).getData();
            assertThat(page.page()).isEqualTo(number);
            assertThat(page.totalPages()).isEqualTo(3);
            assertThat(page.content()).hasSize(1);
            assertThat(page.monthlyTotals()).containsExactly(new MonthlyTotal("KRW", "20000", "12000", "8000", 0), usd);
        }
        assertThat(history.getMyPaymentDetail(owner, 912002).getData().getNetPaid()).isEqualTo("0");
        assertThat(history.getMyPayments(owner, null, 2041, 12, 1, 1).getData().monthlyTotals())
            .containsExactly(new MonthlyTotal("KRW", "30000", "12000", "18000", 0), usd);
        assertThat(history.getMyPayments(owner, null, 2041, 10, 1, 1).getData().monthlyTotals()).isEmpty();
        assertThat(history.getMyPayments(owner, null, 2041, null, 1, 1).getData().monthlyTotals()).isNull();
    }

    @Test
    void invalidRefundsCannotBeHiddenByAnotherPaymentsBalance() {
        addPayment(913001, OWNER, "order", 1, "paid", "2041-05-01 00:00:00");
        addPayment(913002, OWNER, "order", 2, "paid", "2041-05-02 00:00:00");
        addPayment(913003, OWNER, "order", 3, "paid", "2041-05-03 00:00:00");
        jdbc.update("update payment set captured_price=10000 where payment_id between 913001 and 913003");
        jdbc.update("""
            insert into payment_refund (payment_id, refund_price, refund_st) values
            (913001,12000,'done'), (913002,3000,'done'), (913002,-1,'done')
            """);
        var history = new MyPaymentController(amounts, payments, mock(OrderRepository.class));
        var page = history.getMyPayments(new AuthUser(OWNER, "tenant"), "order", 2041, 5, 1, 10).getData();
        assertThat(page.content()).extracting(MyPaymentResponse::getNetPaid).containsExactly("10000", null, null);
        assertThat(page.monthlyTotals()).containsExactly(new MonthlyTotal("KRW", "30000", null, null, 2));
    }

    @Test
    void historyAndDetailOnlyIncludeItemsFromTheCallersOwnOrders() {
        jdbc.update("insert into orders (order_id, user_id) values (914001, ?), (914002, ?)", OWNER, OTHER);
        jdbc.update("""
            insert into order_items (order_id, prod_id, building_id, order_quantity, order_price)
            values (914001, 1, 1, 2, 100), (914002, 1, 1, 5, 200)
            """);
        addPayment(914011, OWNER, "order", 914001, "paid", "2041-04-01 00:00:00");
        addPayment(914012, OWNER, "order", 914002, "paid", "2041-04-01 00:00:00");
        addPayment(914013, OWNER, "monthly_charge", 914001, "paid", "2041-04-01 00:00:00");
        var history = new MyPaymentController(amounts, payments, orders);
        var owner = new AuthUser(OWNER, "tenant");
        var rows = history.getMyPayments(owner, null, 2041, 4, 1, 10).getData().content();
        assertThat(rows).extracting(row -> row.getOrderItems().size()).containsExactly(0, 0, 1);
        assertThat(history.getMyPaymentDetail(owner, 914011).getData().getOrderItems())
            .extracting(MyPaymentResponse.OrderItemInfo::getQuantity).containsExactly(2);
        assertThat(history.getMyPaymentDetail(owner, 914012).getData().getOrderItems()).isEmpty();
    }

    @Test
    void monthlyStatementIncludesLaterPagesButOnlyOwnedMatchingRowsWithinThePaymentMonth() {
        for (int index = 0; index < 11; index++) {
            addPayment(915000 + index, OWNER, "order", index + 1, "paid", "2041-07-31 23:59:59");
        }
        addPayment(915011, OWNER, "order", 12, "paid", "2041-06-30 23:59:59");
        addPayment(915012, OWNER, "order", 13, "paid", "2041-07-01 00:00:00");
        addPayment(915013, OWNER, "monthly_charge", 14, "cancelled", "2041-07-01 00:00:00");
        addPayment(915014, OTHER, "order", 15, "paid", "2041-07-15 00:00:00");
        jdbc.update("update payment set captured_price=10000 where payment_id between 915000 and 915014");
        jdbc.update("update payment set paid_at='2041-07-01 00:00:00' where payment_id=915011");
        jdbc.update("update payment set paid_at='2041-08-01 00:00:00' where payment_id=915012");
        jdbc.update("update payment set currency='USD' where payment_id=915013");
        jdbc.update("""
            insert into payment_refund (payment_id, refund_price, refund_st) values
                (915000, 5000, 'done'), (915000, 3000, 'requested'), (915011, 10000, 'done')
            """);
        var month = YearMonth.of(2041, 7);
        var orders = statements.read(OWNER, month, "order");
        assertThat(orders.payments()).hasSize(12);
        assertThat(orders.payments().getFirst().paymentId()).isEqualTo(915011);
        assertThat(orders.payments().getFirst().netPaid()).isEqualTo("0");
        assertThat(orders.payments().getLast().netPaid()).isEqualTo("5000");
        assertThat(orders.totals()).containsExactly(new MonthlyTotal("KRW", "120000", "15000", "105000", 0));
        var all = statements.read(OWNER, month, null);
        assertThat(all.payments()).hasSize(13);
        assertThat(all.payments().getFirst().netPaid()).isNull();
        assertThat(all.totals()).containsExactly(orders.totals().getFirst(), new MonthlyTotal("USD", "10000", null, null, 1));
        assertThatThrownBy(() -> statements.read(OTHER, month, "monthly_charge"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_NOT_FOUND));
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
