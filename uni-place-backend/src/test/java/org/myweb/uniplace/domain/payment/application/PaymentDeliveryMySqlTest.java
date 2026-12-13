package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Base64;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentApproveRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareMonthlyBatchRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGateway;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGatewayFactory;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayApproveResponse;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayReadyResponse;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundResponse;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoOrderResponse;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverHistoryResponse;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossClient;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "storage.type=local", "app.baseUrl=http://fixture.invalid", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "spring.config.import=optional:file:/tmp/payment-delivery-test-unset.properties",
    "payment.toss.webhook_secret=fixture-signing-key", "payment.reconcile.poll-fixed-delay-ms=86400000",
    "payment.reconcile.max-attempts=2", "payment.reconcile.backoff-seconds=3600"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class PaymentDeliveryMySqlTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
        .withCommand("--log-bin-trust-function-creators=1");

    @Autowired JdbcTemplate jdbc;
    @Autowired MonthlyChargeRepository charges;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RefundService refunds;
    @Autowired PaymentService payments;
    @Autowired PaymentReconcileService reconcile;
    @MockitoBean PaymentGatewayFactory gateways;
    @MockitoBean TossClient toss;
    @MockitoBean NaverPayClient naver;
    @MockitoBean KakaoPayClient kakao;
    @MockitoBean NotificationService notifications;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test
    void concurrentApprovalAndRefundEachReachTheGatewayOnceAndLateReturnsPreserveTheResult() throws Exception {
        int id = 98001;
        addPayment(id);
        jdbc.update("insert into payment_intent (payment_id, provider, intent_st, provider_ref_id) values (?, 'TOSS', 'READY_OK', ?)",
            id, "token-" + id);
        var gateway = mock(PaymentGateway.class);
        when(gateways.get("TOSS")).thenReturn(gateway);
        when(gateway.approve(any())).thenReturn(PaymentGatewayApproveResponse.builder()
            .gatewayStatus("APPROVED").providerPaymentId("token-" + id).merchantUid("merchant-" + id)
            .currency("KRW").capturedPrice(BigDecimal.valueOf(100)).build());
        String complete = event(id, "PAY_COMPLETE");
        concurrently(() -> deliver(complete), () -> deliver(complete));

        assertThat(state(id)).isEqualTo("paid");
        assertThat(orderState(id)).isEqualTo("paid");
        assertThat(attempts(id, "approved")).isOne();
        verify(gateway).approve(any());

        mvc.perform(get("/payments/callback/toss/approval").param("pid", String.valueOf(id)).param("mu", "merchant-" + id))
            .andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("select intent_st from payment_intent where payment_id=?", String.class, id))
            .isEqualTo("APPROVE_OK");

        when(gateway.refund(any())).thenReturn(PaymentGatewayRefundResponse.builder().success(true).confirmedRefundPrice(BigDecimal.valueOf(100)).build());
        var request = new PaymentRefundRequest();
        request.setPaymentId(id);
        request.setRefundReason("fixture");
        Work refund = () -> {
            try {
                refunds.refund("user1", request);
            } catch (BusinessException alreadyRefunded) {
                assertThat(alreadyRefunded.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REFUND_NOT_ALLOWED);
            }
        };
        concurrently(refund, refund);
        deliver(complete);
        mvc.perform(get("/payments/callback/toss/fail").param("pid", String.valueOf(id)).param("mu", "merchant-" + id))
            .andExpect(status().is3xxRedirection());

        payments.abandonByUser("user1", id);
        assertThatThrownBy(() -> payments.retry("user1", id)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_ALREADY_CANCELED));
        verify(gateway).refund(any());
        verify(gateway).approve(any());
        assertThat(state(id)).isEqualTo("cancelled");
        assertThat(orderState(id)).isEqualTo("cancelled");
        assertThat(attempts(id, "failed")).isZero();
        assertThat(jdbc.queryForObject("select sum(refund_price) from payment_refund where payment_id=? and refund_st='done'",
            Integer.class, id)).isEqualTo(100);
    }

    @Test
    void redeliveryWithReorderedJsonLeavesTheRetryBudgetForNewEvidence() throws Exception {
        int id = 98002;
        addPayment(id);
        when(toss.getByOrderId("merchant-" + id)).thenThrow(new IllegalStateException("fixture provider offline"));
        String first = event(id, "WAIT");
        String replay = """
            { "data": { "payToken": "token-98002", "status": "WAIT", "orderId": "merchant-98002" } }
            """;
        concurrently(() -> deliver(first), () -> deliver(replay));
        assertThat(state(id)).isEqualTo("pending");
        assertThat(attempts(id, "requested")).isOne();
        assertThat(jdbc.queryForObject("select count(*) from payment_intent where payment_id=?", Integer.class, id)).isOne();

        deliver(event(id, "UPDATED"));
        deliver(first);
        assertThat(state(id)).isEqualTo("disputed");
        assertThat(orderState(id)).isEqualTo("ordered");
        assertThat(attempts(id, "requested")).isEqualTo(2);
        payments.abandonByUser("user1", id);
        var replacement = new PaymentPrepareRequest();
        replacement.setOrderId(id);
        replacement.setServiceGoodsId(1);
        replacement.setProvider("KAKAO");
        assertThatThrownBy(() -> payments.prepare("user1", replacement)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        assertThatThrownBy(() -> payments.retry("user1", id)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        assertThat(state(id)).isEqualTo("disputed");
        verify(toss, times(2)).getByOrderId("merchant-" + id);
    }

    @Test
    void pollAndWebhookApplyOneVerifiedProviderResult() throws Exception {
        int id = 98003;
        addPayment(id);
        when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
            {"status":"DONE","orderId":"merchant-98003","paymentKey":"token-98003","totalAmount":100,"currency":"KRW"}
            """));
        concurrently(reconcile::reconcilePendingPayments, () -> deliver(event(id, "PAY_COMPLETE")));
        assertThat(state(id)).isEqualTo("paid");
        assertThat(orderState(id)).isEqualTo("paid");
        assertThat(attempts(id, "requested")).isOne();
        assertThat(attempts(id, "approved")).isOne();
        verify(toss).getByOrderId("merchant-" + id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"KAKAO", "TOSS"})
    void aPartialProviderRefundNeedsReviewBeforeChangingAnOpenOrder(String provider) throws Exception {
        int id = provider.equals("KAKAO") ? 98004 : 98005;
        addPayment(id);
        jdbc.update("update payment set provider=?, provider_payment_id=? where payment_id=?", provider, "token-" + id, id);
        if (provider.equals("KAKAO")) {
            when(kakao.order(any())).thenReturn(json.readValue("""
                {"status":"PART_CANCEL_PAYMENT","tid":"token-98004","partner_order_id":"merchant-98004","amount":{"total":100}}
                """, KakaoOrderResponse.class));
        } else {
            when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
                {"status":"PARTIAL_CANCELED","orderId":"merchant-98005","totalAmount":100,"balanceAmount":20}
                """));
        }

        reconcile.triggerFromWebhook(id);
        assertThat(state(id)).isEqualTo("disputed");
        assertThat(orderState(id)).isEqualTo("ordered");
        assertThat(attempts(id, "approved")).isZero();
    }

    @Test
    void naverFullCancellationAfterApprovalWinsRegardlessOfListOrder() throws Exception {
        int id = 98006;
        addPayment(id);
        jdbc.update("update payment set provider='NAVER', provider_payment_id='token-98006' where payment_id=?", id);
        when(naver.getHistoryByPaymentId(eq("token-98006"), any())).thenReturn(json.readValue("""
            {"code":"Success","body":{"list":[
              {"admissionTypeCode":"01","admissionState":"SUCCESS","paymentId":"token-98006","merchantPayKey":"merchant-98006","totalPayAmount":100},
              {"admissionTypeCode":"03","admissionState":"FAILED","paymentId":"token-98006","merchantPayKey":"merchant-98006","totalPayAmount":100},
              {"admissionTypeCode":"03","admissionState":"SUCCESS","paymentId":"token-98006","merchantPayKey":"merchant-98006","totalPayAmount":100}
            ]}}
            """, NaverHistoryResponse.class));

        reconcile.triggerFromWebhook(id);
        assertThat(state(id)).isEqualTo("cancelled");
        assertThat(orderState(id)).isEqualTo("cancelled");
        assertThat(attempts(id, "approved")).isZero();
    }

    @Test
    void anOlderCancelledPaymentLeavesTheOrderAvailableForItsReplacement() throws Exception {
        int cancelled = 98007;
        int replacement = 98008;
        addPayment(cancelled);
        addPayment(replacement);
        jdbc.update("update payment set target_id=? where payment_id=?", cancelled, replacement);
        when(toss.getByOrderId("merchant-" + cancelled)).thenReturn(json.readTree("""
            {"status":"CANCELED","orderId":"merchant-98007","paymentKey":"token-98007"}
            """));

        payments.failFromCallback(replacement, "merchant-" + replacement, "DECLINED", "fixture");
        assertThat(orderState(cancelled)).isEqualTo("ordered");
        payments.retry("user1", replacement);

        deliver(event(cancelled, "UPDATED"));
        assertThat(state(cancelled)).isEqualTo("cancelled");
        assertThat(state(replacement)).isEqualTo("ready");
        assertThat(orderState(cancelled)).isEqualTo("ordered");
    }

    @Test
    void identicalReferenceOnlyDeliveriesConsumeOneAttempt() throws Exception {
        int id = 98009;
        addPayment(id);
        jdbc.update("insert into payment_intent (payment_id, provider, intent_st, provider_ref_id) values (?, 'TOSS', 'READY_OK', ?)",
            id, "token-" + id);
        String body = """
            {"data":{"status":"WAIT","paymentKey":"token-98009"}}
            """;
        when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
            {"status":"WAIT"}
            """));
        concurrently(() -> deliver(body), () -> deliver(body));
        assertThat(state(id)).isEqualTo("pending");
        assertThat(attempts(id, "requested")).isOne();
    }

    @Test
    void changingProviderOrSplittingAMonthlyBatchPreservesTheReviewHold() {
        int id = 98010;
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            values (98101, 1, 'rent', '2040-10', 50, 'unpaid'), (98102, 1, 'rent', '2040-11', 50, 'unpaid')
            """);
        jdbc.update("""
            insert into payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                 provider, merchant_uid, payment_st, idempotency_key)
            values (?, 'user1', 2, 'monthly_charge', 98101, 100, 'TOSS', 'merchant-98010', 'disputed', 'MCB:TOSS:98101,98102')
            """, id);
        var single = new PaymentPrepareRequest();
        single.setChargeId(98102);
        single.setServiceGoodsId(2);
        single.setProvider("KAKAO");
        var batch = new PaymentPrepareMonthlyBatchRequest();
        batch.setChargeIds(List.of(98102));
        batch.setServiceGoodsId(2);
        batch.setProvider("KAKAO");

        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        assertThatThrownBy(() -> payments.prepareMonthlyChargeBatch("user1", batch)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        verifyNoInteractions(gateways);
    }

    @Test
    void overdueAndUnpaidChargesSettleTogetherAndCanBeRepaidAfterFullRefund() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            values (98120, 1, 'rent', '2045-01', 40, 'overdue'), (98121, 1, 'rent', '2045-02', 60, 'unpaid'),
                   (98122, 1, 'rent', '2045-03', 80, 'paid')
            """);
        var gateway = rentGateway();
        var batch = rentBatch(98120, 98121, 98120, 98122);
        assertThatThrownBy(() -> payments.prepareMonthlyChargeBatch("user2", batch))
            .isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_ACCESS_DENIED));
        var ready = payments.prepareMonthlyChargeBatch("user1", batch);
        verify(gateway).ready(argThat(r -> r.getTotalPrice().intValueExact() == 100));
        int id = ready.getPaymentId();
        when(gateway.approve(any())).thenReturn(PaymentGatewayApproveResponse.builder()
            .gatewayStatus("APPROVED").providerPaymentId("rent-" + id).merchantUid(ready.getMerchantUid())
            .currency("KRW").capturedPrice(BigDecimal.valueOf(100)).build());
        var approval = new PaymentApproveRequest();
        approval.setPaymentId(id);
        assertThat(payments.approve("user1", approval).getPaymentSt()).isEqualTo("paid");
        assertThat(payments.approve("user1", approval).getPaymentSt()).isEqualTo("paid");
        verify(gateway).approve(any());
        assertThat(jdbc.queryForList("select charge_id from monthly_charge where payment_id=? and charge_st='paid' order by charge_id",
            Integer.class, id)).containsExactly(98120, 98121);
        assertThat(charges.markOverdueIfUnpaid(98121)).isZero();
        assertThat(jdbc.queryForObject("select payment_id from monthly_charge where charge_id=98121", Integer.class)).isEqualTo(id);
        assertThatThrownBy(() -> payments.prepareMonthlyChargeBatch("user1", batch))
            .isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.BILLING_CHARGE_ALREADY_PAID));

        var refund = new PaymentRefundRequest();
        refund.setPaymentId(id);
        refund.setRefundReason("fixture");
        when(gateway.refund(any())).thenReturn(PaymentGatewayRefundResponse.builder()
            .success(true).confirmedRefundPrice(BigDecimal.valueOf(100)).build());
        refunds.refund("user1", refund);
        assertThat(charges.markOverdueIfUnpaid(98121)).isOne();
        assertThat(charges.markOverdueIfUnpaid(98121)).isZero();
        var replacement = payments.prepareMonthlyChargeBatch("user1", batch);
        assertThat(replacement.getPaymentId()).isNotEqualTo(id);
        assertThat(state(id)).isEqualTo("cancelled");
        assertThat(payments.prepareMonthlyChargeBatch("user1", batch).getPaymentId()).isEqualTo(replacement.getPaymentId());
    }

    @Test
    void aSingleOverdueChargeCannotReuseTheFullBatchOrOverlapAnUnconfirmedApproval() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            values (98124, 1, 'rent', '2045-04', 30, 'overdue'), (98125, 1, 'rent', '2045-05', 70, 'unpaid')
            """);
        var gateway = rentGateway();
        var batch = payments.prepareMonthlyChargeBatch("user1", rentBatch(98124, 98125));
        var single = new PaymentPrepareRequest();
        single.setChargeId(98124);
        single.setServiceGoodsId(2);
        single.setProvider("TOSS");
        var ready = payments.prepare("user1", single);
        assertThat(ready.getPaymentId()).isNotEqualTo(batch.getPaymentId());
        verify(gateway).ready(argThat(r -> r.getTotalPrice().intValueExact() == 30));
        var approval = new PaymentApproveRequest();
        approval.setPaymentId(batch.getPaymentId());
        when(gateway.approve(any())).thenThrow(new IllegalStateException("fixture connection interrupted"));
        assertThatThrownBy(() -> payments.approve("user1", approval)).hasMessageContaining("fixture connection");
        assertThat(state(batch.getPaymentId())).isEqualTo("pending");
        approval.setPaymentId(ready.getPaymentId());
        assertThatThrownBy(() -> payments.approve("user1", approval))
            .isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        assertThat(state(ready.getPaymentId())).isEqualTo("ready");
        verify(gateway).approve(any());
    }

    private PaymentGateway rentGateway() {
        var gateway = mock(PaymentGateway.class);
        when(gateways.get("TOSS")).thenReturn(gateway);
        when(gateway.ready(any())).thenAnswer(call -> PaymentGatewayReadyResponse.builder()
            .providerRefId("rent-" + java.util.UUID.randomUUID()).build());
        return gateway;
    }

    private PaymentPrepareMonthlyBatchRequest rentBatch(Integer... ids) {
        var batch = new PaymentPrepareMonthlyBatchRequest();
        batch.setChargeIds(List.of(ids));
        batch.setServiceGoodsId(2);
        batch.setProvider("TOSS");
        return batch;
    }

    @Test
    void providerApprovalSurvivesAFailedLocalCommitAndReconcilesEveryChargeWithoutSendingAgain() throws Exception {
        int payment = 98011;
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            values (98103, 1, 'rent', '2041-01', 40, 'unpaid'), (98104, 1, 'rent', '2041-02', 60, 'unpaid')
            """);
        jdbc.update("""
            insert into payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                 provider, merchant_uid, payment_st, idempotency_key)
            values (?, 'user1', 2, 'monthly_charge', 98103, 100, 'NAVER', 'merchant-98011', 'ready', 'MCB:NAVER:98103,98104')
            """, payment);
        jdbc.update("insert into payment_intent (payment_id, provider, intent_st, provider_ref_id) values (?, 'NAVER', 'READY_OK', 'reserve-98011')",
            payment);
        var gateway = mock(PaymentGateway.class);
        when(gateways.get("NAVER")).thenReturn(gateway);
        when(gateway.approve(any())).thenReturn(PaymentGatewayApproveResponse.builder()
            .gatewayStatus("SUCCESS").providerPaymentId("captured-98011").merchantUid("merchant-98011")
            .currency("KRW").capturedPrice(BigDecimal.valueOf(100)).build());
        var approval = new PaymentApproveRequest();
        approval.setPaymentId(payment);
        approval.setPgToken("captured-98011");

        jdbc.execute("""
            create trigger fixture_payment_commit_failure before update on monthly_charge
            for each row begin
                if new.charge_id = 98104 and new.payment_id = 98011 then
                    signal sqlstate '45000' set message_text = 'fixture settlement write failed';
                end if;
            end
            """);
        try {
            assertThatThrownBy(() -> payments.approve("user1", approval))
                .hasStackTraceContaining("fixture settlement write failed");
        } finally {
            jdbc.execute("drop trigger fixture_payment_commit_failure");
        }
        assertThat(state(payment)).isEqualTo("pending");
        assertThat(jdbc.queryForObject("select approval_lookup_ref from payment where payment_id=?", String.class, payment))
            .isEqualTo("captured-98011");
        assertThat(jdbc.queryForList("select charge_st from monthly_charge where charge_id in (98103,98104)", String.class))
            .containsExactly("unpaid", "unpaid");
        assertThat(attempts(payment, "requested")).isOne();
        assertThat(attempts(payment, "approved")).isZero();
        assertThat(payments.approve("user1", approval).getPaymentSt()).isEqualTo("pending");
        payments.abandonByUser("user1", payment);
        assertThat(state(payment)).isEqualTo("pending");
        verify(gateway).approve(any());

        jdbc.update("update payment set approval_requested_at='2026-01-01 00:00:00' where payment_id=?", payment);
        when(naver.getHistoryByPaymentId(eq("captured-98011"), any())).thenReturn(json.readValue("""
            {"code":"Success","body":{"list":[
              {"admissionTypeCode":"01","admissionState":"SUCCESS","paymentId":"captured-98011","merchantPayKey":"merchant-98011","totalPayAmount":100}
            ]}}
            """, NaverHistoryResponse.class));
        reconcile.triggerFromWebhook(payment);

        assertThat(state(payment)).isEqualTo("paid");
        assertThat(attempts(payment, "approved")).isOne();
        assertThat(jdbc.queryForList("select charge_id from monthly_charge where payment_id=? and charge_st='paid' order by charge_id",
            Integer.class, payment)).containsExactly(98103, 98104);
        assertThat(payments.approve("user1", approval).getPaymentSt()).isEqualTo("paid");
        verify(gateway).approve(any());
    }

    @Test
    void aFailedCheckoutPreparationRestoresTheReservedStockOnce() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        int order = 98012;
        jdbc.update("insert into orders (order_id, user_id, total_price) values (?, 'user1', 100)", order);
        jdbc.update("""
            insert into product_building_stock (prod_id, building_id, stock)
            values (1, 1, 3) on duplicate key update stock=3
            """);
        jdbc.update("""
            insert into order_items (order_id, prod_id, building_id, order_quantity, order_price)
            values (?, 1, 1, 2, 100)
            """, order);
        var gateway = mock(PaymentGateway.class);
        when(gateways.get("TOSS")).thenReturn(gateway);
        when(gateway.ready(any())).thenThrow(new IllegalStateException("fixture gateway unavailable"));
        var request = new PaymentPrepareRequest();
        request.setOrderId(order);
        request.setProvider("TOSS");
        request.setServiceGoodsId(1);
        assertThatThrownBy(() -> payments.prepare("user1", request)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_GATEWAY_ERROR));

        assertThat(orderState(order)).isEqualTo("cancelled");
        assertThat(jdbc.queryForList("select payment_st from payment where target_type='order' and target_id=?", String.class, order))
            .containsExactly("cancelled");
        assertThat(jdbc.queryForObject("select stock from product_building_stock where prod_id=1 and building_id=1", Integer.class))
            .isEqualTo(5);
        assertThatThrownBy(() -> payments.prepare("user1", request)).isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("select stock from product_building_stock where prod_id=1 and building_id=1", Integer.class))
            .isEqualTo(5);
        verify(gateway).ready(any());
    }

    private void addPayment(int id) {
        jdbc.update("""
            insert into orders (order_id, user_id, total_price) values (?, 'user1', 100)
            """, id);
        jdbc.update("""
            insert into payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                 captured_price, provider, merchant_uid, payment_st)
            values (?, 'user1', 1, 'order', ?, 100, 0, 'TOSS', ?, 'ready')
            """, id, id, "merchant-" + id);
    }

    private String state(int id) {
        return jdbc.queryForObject("select payment_st from payment where payment_id=?", String.class, id);
    }

    private String orderState(int id) {
        return jdbc.queryForObject("select order_st from orders where order_id=?", String.class, id);
    }

    private int attempts(int id, String status) {
        return jdbc.queryForObject("select count(*) from payment_attempt where payment_id=? and attempt_st=?",
            Integer.class, id, status);
    }

    private String event(int id, String status) {
        return """
            {"data":{"status":"%s","orderId":"merchant-%d","payToken":"token-%d"}}
            """.formatted(status, id, id);
    }

    private void deliver(String body) throws Exception {
        String time = String.valueOf(Instant.now().getEpochSecond());
        var hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec("fixture-signing-key".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = Base64.getEncoder().encodeToString(hmac.doFinal((body + ":" + time).getBytes(StandardCharsets.UTF_8)));
        mvc.perform(post("/payments/webhook/toss").contentType("application/json").content(body)
            .header("tosspayments-webhook-signature", "v1:" + signature)
            .header("tosspayments-webhook-transmission-time", time)).andExpect(status().isOk());
    }

    @FunctionalInterface
    interface Work {
        void run() throws Exception;
    }

    private void concurrently(Work first, Work second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); first.run(); return null; });
            var b = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); second.run(); return null; });
            a.get(40, TimeUnit.SECONDS);
            b.get(40, TimeUnit.SECONDS);
        }
    }
}
