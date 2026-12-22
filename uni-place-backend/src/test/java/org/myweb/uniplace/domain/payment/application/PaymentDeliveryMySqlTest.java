package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Base64;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentApproveRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareMonthlyBatchRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentPrepareResponse;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGateway;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGatewayFactory;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayApproveResponse;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayReadyRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayReadyResponse;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundResponse;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoOrderResponse;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverHistoryResponse;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossClient;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.JwtProvider;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired ObjectMapper json;
    @Autowired RefundService refunds;
    @Autowired PaymentService payments;
    @Autowired PaymentReconcileService reconcile;
    @MockitoBean PaymentGatewayFactory gateways;
    @MockitoBean TossClient toss;
    @MockitoBean NaverPayClient naver;
    @MockitoBean KakaoPayClient kakao;
    @MockitoBean NotificationService notifications;
    @MockitoBean SlackNotificationService slack;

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
        jdbc.update("""
            insert into room_service_order(parent_order_id,user_id,room_id,total_price,order_st)
            select ?, 'user1',room_id,100,'requested' from rooms order by room_id limit 1
            """, id);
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
        assertThat(serviceState(id)).isEqualTo("paid");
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
        assertThat(serviceState(id)).isEqualTo("cancelled");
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
    void aFullPageOfDeferredApprovalsDoesNotBlockTheNextPayment() throws Exception {
        int first = 96999;
        int next = 97950;
        addApprovedAtProvider(first);
        addApprovedAtProvider(next);
        jdbc.update("update payment set approval_requested_at='2099-01-01 00:00:00' where payment_id=?", first);
        // Keep the rest of the first page inside the approval grace period.
        jdbc.update("""
            insert into payment (payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                                 provider,merchant_uid,payment_st,approval_requested_at)
            with recursive deferred(n) as (select 97000 union all select n+1 from deferred where n < 97198)
            select n,'user1',1,'order',n,100,'TOSS',concat('deferred-',n),'pending','2099-01-01 00:00:00'
            from deferred
            """);
        int incoming = jdbc.queryForObject("select max(payment_id) + 10000 from payment", Integer.class);
        try {
            reconcile.reconcilePendingPayments();
            assertThat(state(next)).isEqualTo("ready");
            jdbc.update("update payment set approval_requested_at=null where payment_id=?", first);
            addApprovedAtProvider(incoming);

            reconcile.reconcilePendingPayments();
            assertThat(state(next)).isEqualTo("paid");
            assertThat(state(first)).isEqualTo("ready");
            assertThat(state(incoming)).isEqualTo("ready");
            verify(toss, never()).getByOrderId(startsWith("deferred-"));
        } finally {
            jdbc.update("delete from payment where payment_id between 97000 and 97198 and merchant_uid like 'deferred-%'");
        }

        reconcile.reconcilePendingPayments();
        for (int id : List.of(first, next, incoming)) {
            assertThat(state(id)).isEqualTo("paid");
            assertThat(orderState(id)).isEqualTo("paid");
            assertThat(attempts(id, "approved")).isOne();
            verify(toss).getByOrderId("merchant-" + id);
        }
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
    void lateNotificationsNeverReplaceTheActiveCheckoutReferenceOrSpendItsBudget() throws Exception {
        int id = 98013;
        addPayment(id);
        jdbc.update("""
            insert into payment_intent (payment_id, provider, intent_st, provider_ref_id)
            values (?, 'TOSS', 'CANCELED', 'old-token'), (?, 'TOSS', 'READY_OK', 'token-98013')
            """, id, id);
        deliver(event(id, "PAY_COMPLETE").replace("token-98013", "old-token"));
        deliver(event(id, "UPDATED").replace("token-98013", "unknown-token"));
        assertThat(state(id)).isEqualTo("ready");
        assertThat(attempts(id, "requested")).isZero();
        assertThat(jdbc.queryForList("select provider_ref_id from payment_intent where payment_id=? order by payment_intent_id",
            String.class, id)).containsExactly("old-token", "token-98013");
        verifyNoInteractions(gateways, toss);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TOSS", "KAKAO"})
    void conflictingCancellationCannotReleaseReservedInventory(String provider) throws Exception {
        boolean isToss = provider.equals("TOSS");
        int start = isToss ? 98200 : 98220;
        for (int offset = 0; offset < 5; offset++) {
            int id = start + offset;
            addPayment(id);
            jdbc.update("update payment set provider=?, provider_payment_id=? where payment_id=?", provider, "token-" + id, id);
            jdbc.update("""
                insert into product_building_stock (prod_id, building_id, stock)
                values (1, 1, 3) on duplicate key update stock=3
                """);
            jdbc.update("""
                insert into order_items (order_id, prod_id, building_id, order_quantity, order_price)
                values (?, 1, 1, 2, 100)
                """, id);
            String order = offset == 0 ? "another-order" : "merchant-" + id;
            String ref = offset == 1 ? "another-token" : "token-" + id;
            int total = offset == 2 ? 150 : 100;
            int balance = offset == 3 ? 20 : 0;
            if (isToss) {
                when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
                    {"status":"CANCELED","orderId":"%s","paymentKey":"%s","totalAmount":%d,"balanceAmount":%d}
                    """.formatted(order, ref, total, balance)));
            } else {
                when(kakao.order(any())).thenReturn(json.readValue("""
                    {"status":"CANCEL_PAYMENT","partner_order_id":"%s","tid":"%s","amount":{"total":%d},
                     "canceled_amount":{"total":100},"cancel_available_amount":{"total":%d}}
                    """.formatted(order, ref, total, balance), KakaoOrderResponse.class));
            }

            reconcile.triggerFromWebhook(id);
            reconcile.triggerFromWebhook(id);
            boolean verified = offset == 4;
            assertThat(state(id)).as("payment %s", id).isEqualTo(verified ? "cancelled" : "disputed");
            assertThat(orderState(id)).isEqualTo(verified ? "cancelled" : "ordered");
            assertThat(attempts(id, "requested")).isOne();
            assertThat(jdbc.queryForObject("select stock from product_building_stock where prod_id=1 and building_id=1", Integer.class))
                .isEqualTo(verified ? 5 : 3);
        }
    }

    @Test
    void tossCheckoutCanAcquireItsFirstPaymentKeyFromAVerifiedLookup() throws Exception {
        int id = 98014;
        addPayment(id);
        jdbc.update("""
            insert into payment_intent (payment_id, provider, intent_st, provider_ref_id)
            values (?, 'TOSS', 'READY_OK', 'merchant-98014')
            """, id);
        when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
            {"status":"DONE","paymentKey":"token-98014","orderId":"merchant-98014","totalAmount":100,"balanceAmount":100}
            """));
        deliver(event(id, "UPDATED"));
        assertThat(orderState(id)).isEqualTo("paid");
        assertThat(jdbc.queryForObject("select provider_payment_id from payment where payment_id=?", String.class, id))
            .isEqualTo("token-98014");
        assertThat(jdbc.queryForObject("select count(*) from payment_intent where payment_id=?", Integer.class, id)).isOne();
    }

    @Test
    void aCheckoutWithoutACapturedAmountCannotBeSettledForTheRequestedPrice() throws Exception {
        addPayment(98015);
        when(toss.getByOrderId("merchant-98015")).thenReturn(json.readTree("""
            {"status":"DONE","paymentKey":"token-98015","orderId":"merchant-98015"}
            """));
        addPayment(98016);
        jdbc.update("update payment set provider='KAKAO', provider_payment_id='token-98016' where payment_id=98016");
        when(kakao.order(any())).thenReturn(json.readValue("""
            {"status":"SUCCESS_PAYMENT","tid":"token-98016","partner_order_id":"merchant-98016"}
            """, KakaoOrderResponse.class));
        for (int id : List.of(98015, 98016)) {
            reconcile.triggerFromWebhook(id);
            assertThat(state(id)).isEqualTo("disputed");
            assertThat(orderState(id)).isEqualTo("ordered");
            assertThat(attempts(id, "approved")).isZero();
        }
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
        verify(notifications).notifyUser(eq("user1"), eq("PAY_FAIL"),
                argThat(message -> message.contains("결제") && !message.contains("fixture")),
                isNull(), any(), eq(replacement), eq("/payments/" + replacement));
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
    void aRefundedBatchCanBePaidAgainWithoutReusingTheRefundedPayment() throws Exception {
        addCharges(98401, "2042-01", "2042-02");
        int original = 98400;
        jdbc.update("""
            insert into payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                                 captured_price, provider, provider_payment_id, merchant_uid, payment_st, paid_at, idempotency_key)
            values (?, 'user1', 2, 'monthly_charge', 98402, 100, 100, 'NAVER', 'paid-98400', 'merchant-98400',
                    'paid', now(), 'MCB:NAVER:98402,98401')
            """, original);
        jdbc.update("update monthly_charge set charge_st='paid', payment_id=? where charge_id in (98401,98402)", original);
        var gateway = batchGateway();
        var refund = new PaymentRefundRequest();
        refund.setPaymentId(original);
        refund.setRefundPrice(BigDecimal.valueOf(30));
        refunds.refund("user1", refund);
        assertThatThrownBy(() -> prepareBatch(98401, 98402)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BILLING_CHARGE_ALREADY_PAID));
        refund.setRefundPrice(null);
        refunds.refund("user1", refund);

        var one = new AtomicReference<PaymentPrepareResponse>();
        var two = new AtomicReference<PaymentPrepareResponse>();
        concurrently(() -> one.set(prepareBatch(98402, 98401)), () -> two.set(prepareBatch(98401, 98402, 98401)));
        int next = one.get().getPaymentId();
        assertThat(next).isNotEqualTo(original);
        assertThat(two.get().getPaymentId()).isEqualTo(next);
        assertThat(two.get().getRedirectPcUrl()).isEqualTo(one.get().getRedirectPcUrl()).isNotBlank();
        verify(gateway).ready(any());
        assertThat(jdbc.queryForObject("select count(*) from payment_intent where payment_id=?", Integer.class, next)).isOne();
        assertThat(jdbc.queryForObject("select idempotency_key from payment where payment_id=?", String.class, original))
            .isEqualTo("MCB:NAVER:98402,98401");
        assertThat(jdbc.queryForObject("select sum(refund_price) from payment_refund where payment_id=? and refund_st='done'",
            Integer.class, original)).isEqualTo(100);
        assertThatThrownBy(() -> payments.retry("user1", original)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_ALREADY_CANCELED));
        payments.cancelFromCallback(original, "merchant-98400");
        assertThat(state(next)).isEqualTo("ready");

        var approval = new PaymentApproveRequest();
        approval.setPaymentId(next);
        approval.setPgToken("paid-" + next);
        when(gateway.approve(any())).thenReturn(PaymentGatewayApproveResponse.builder()
            .gatewayStatus("SUCCESS").providerPaymentId("paid-" + next).merchantUid(one.get().getMerchantUid())
            .currency("KRW").capturedPrice(BigDecimal.valueOf(100)).build());
        payments.approve("user1", approval);
        assertThat(jdbc.queryForList("select charge_id from monthly_charge where payment_id=? and charge_st='paid' order by charge_id",
            Integer.class, next)).containsExactly(98401, 98402);
        assertThat(state(original)).isEqualTo("cancelled");
        refund.setPaymentId(next);
        refunds.refund("user1", refund);
        int third = prepareBatch(98401, 98402).getPaymentId();
        assertThat(third).isNotIn(original, next);
        assertThat(state(next)).isEqualTo("cancelled");
        assertThat(state(third)).isEqualTo("ready");
        verify(gateway, times(2)).ready(any());
    }

    @Test
    void singleChargePreparationNeverReusesABatchOrAnotherChargesKey() {
        addCharges(98403, "2042-03", "2042-04");
        var gateway = batchGateway();
        var batch = prepareBatch(98403, 98404);
        var single = new PaymentPrepareRequest();
        single.setServiceGoodsId(2);
        single.setChargeId(98403);
        single.setProvider("NAVER");
        single.setIdempotencyKey("single-98403");
        var first = payments.prepare("user1", single);
        assertThat(first.getPaymentId()).isNotEqualTo(batch.getPaymentId());
        assertThat(jdbc.queryForObject("select total_price from payment where payment_id=?", Integer.class, first.getPaymentId()))
            .isEqualTo(40);
        single.setChargeId(98404);
        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_INVALID_TARGET));
        single.setIdempotencyKey(" mcb:NAVER:98403,98404 ");
        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verify(gateway, times(2)).ready(any());
    }

    @Test
    void concurrentFirstBatchUsesOneCheckoutForTheSameSetOfCharges() throws Exception {
        addCharges(98405, "2042-05", "2042-06");
        var gateway = batchGateway();
        var first = new AtomicReference<PaymentPrepareResponse>();
        var second = new AtomicReference<PaymentPrepareResponse>();
        concurrently(() -> first.set(prepareBatch(98405, 98406)), () -> second.set(prepareBatch(98406, 98405)));
        assertThat(first.get().getPaymentId()).isEqualTo(second.get().getPaymentId());
        assertThat(first.get().getProviderRefId()).isEqualTo(second.get().getProviderRefId());
        verify(gateway).ready(any());
    }

    @Test
    void staleAmountOrPaidChargeRequiresANewSelectionBeforeContactingTheProvider() throws Exception {
        addCharges(98407, "2042-07", "2042-08");
        String token = "Bearer " + jwt.createAccessToken("user1", "user");
        String path = "/payments/prepare/monthly-batch";
        String payload = """
            {"serviceGoodsId":2,"provider":"NAVER","chargeIds":[98407,98408],"expectedTotalPrice":100}
            """;
        jdbc.update("update monthly_charge set price=50 where charge_id=98407");
        mvc.perform(post(path).header("Authorization", token).contentType("application/json").content(payload))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_SELECTION_CHANGED"));
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=98407");
        jdbc.update("update monthly_charge set price=100 where charge_id=98408");
        mvc.perform(post(path).header("Authorization", token).contentType("application/json").content(payload))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_SELECTION_CHANGED"));
        assertThat(jdbc.queryForObject("select count(*) from payment where target_type='monthly_charge' and target_id in (98407,98408)",
            Integer.class)).isZero();
        verifyNoInteractions(gateways);

        var gateway = batchGateway();
        String refreshed = payload.replace("98407,", "");
        mvc.perform(post(path).header("Authorization", token).contentType("application/json").content(refreshed))
            .andExpect(status().isOk()).andExpect(jsonPath("$.paymentSt").value("ready"));
        // Legacy clients may still send a selection with already paid charges.
        var same = prepareBatch(98407, 98408);
        assertThat(same.getPaymentSt()).isEqualTo("ready");
        verify(gateway).ready(any());
    }

    @Test
    void cancellationWithoutAConfirmedFullRefundDoesNotOpenAnotherCheckout() {
        addCharges(98409, "2042-09", "2042-10");
        jdbc.update("""
            insert into payment (user_id, service_goods_id, target_type, target_id, total_price,
                                 captured_price, provider, merchant_uid, payment_st, paid_at, idempotency_key)
            values ('user1', 2, 'monthly_charge', 98409, 100, 100, 'NAVER', 'unverified-batch',
                    'cancelled', now(), 'MCB:98409,98410')
            """);
        jdbc.update("""
            insert into payment_refund (payment_id, refund_price, refund_st)
            select payment_id, 100, 'requested' from payment where merchant_uid='unverified-batch'
            """);
        assertThatThrownBy(() -> prepareBatch(98409, 98410)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        verifyNoInteractions(gateways);
    }

    @Test
    void onlyRecentReadyCheckoutsAreShared() {
        addCharges(98411, "2042-11", "2042-12");
        var gateway = batchGateway();
        doReturn(
            PaymentGatewayReadyResponse.builder().providerRefId("old-checkout").redirectPcUrl("https://fixture.invalid/old").build(),
            PaymentGatewayReadyResponse.builder().providerRefId("new-checkout").redirectPcUrl("https://fixture.invalid/new").build())
            .when(gateway).ready(any());
        var first = prepareBatch(98411, 98412);
        assertThat(prepareBatch(98412, 98411).getProviderRefId()).isEqualTo("old-checkout");
        expireCheckout(first.getPaymentId());
        var fresh = prepareBatch(98411, 98412);
        assertThat(fresh.getPaymentId()).isEqualTo(first.getPaymentId());
        assertThat(fresh.getProviderRefId()).isEqualTo("new-checkout");
        verify(gateway, times(2)).ready(any());
    }

    @Test
    void aLegacyDuplicateCannotBeCollectedAgainEvenIfOnlyOneChargeIsSelected() {
        addCharges(98415, "2045-03", "2045-03");
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=98415");
        var single = new PaymentPrepareRequest();
        single.setServiceGoodsId(2);
        single.setProvider("NAVER");
        single.setChargeId(98416);
        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BILLING_DUPLICATE_RENT));
        assertThatThrownBy(() -> prepareBatch(98416)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BILLING_DUPLICATE_RENT));
        jdbc.update("update monthly_charge set charge_type=' MONTHLY_RENT ' where charge_id=98415");
        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BILLING_DUPLICATE_RENT));
        jdbc.update("update monthly_charge set charge_type='charge' where charge_id=98416");
        assertThatThrownBy(() -> prepareBatch(98416)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.BILLING_DUPLICATE_RENT));
        verifyNoInteractions(gateways);
    }

    @Test
    void zeroRentNeverBecomesAPaymentTargetWhenCombinedWithANonzeroCharge() throws Exception {
        addCharges(98417, "2045-05", "2045-06");
        jdbc.update("update monthly_charge set price=0 where charge_id=98417");
        String token = "Bearer " + jwt.createAccessToken("user1", "user");
        mvc.perform(post("/payments/prepare/monthly-batch").header("Authorization", token)
                .contentType("application/json").content("""
                    {"serviceGoodsId":2,"provider":"NAVER","chargeIds":[98417,98418],"expectedTotalPrice":60}
                    """)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PAYMENT_SELECTION_CHANGED"));
        verifyNoInteractions(gateways);
        var gateway = batchGateway();
        var legacy = prepareBatch(98417, 98418);
        assertThat(jdbc.queryForObject("select idempotency_key from payment where payment_id=?",
                String.class, legacy.getPaymentId())).isEqualTo("MCB:NAVER:98418");
        assertThat(prepareBatch(98418).getPaymentId()).isEqualTo(legacy.getPaymentId());
        verify(gateway).ready(any());
    }

    @Test
    void zeroTotalAndNegativeLinesCannotStartACheckout() {
        addCharges(98413, "2045-01", "2045-02");
        jdbc.update("update monthly_charge set price=0 where charge_id=98413");
        var single = new PaymentPrepareRequest();
        single.setServiceGoodsId(2);
        single.setChargeId(98413);
        single.setProvider("NAVER");
        assertThatThrownBy(() -> payments.prepare("user1", single)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_INVALID_TARGET));
        assertThatThrownBy(() -> prepareBatch(98413)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_INVALID_TARGET));
        jdbc.update("update monthly_charge set price=-10 where charge_id=98413");
        assertThatThrownBy(() -> prepareBatch(98413, 98414)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_INVALID_TARGET));
        verifyNoInteractions(gateways);
    }

    @Test
    void checksTheLockedTotalAndWholeWonTaxBeforeWritingOrCallingTheGateway() throws Exception {
        addCharges(98419, "2045-07", "2045-08");
        jdbc.update("update monthly_charge set price=2147483588 where charge_id=98419");
        String token = "Bearer " + jwt.createAccessToken("user1", "user");
        String body = """
            {"serviceGoodsId":2,"provider":"NAVER","chargeIds":[98419,98420],
             "expectedTotalPrice":%s,"taxExScopeAmount":%s}
            """;
        String path = "/payments/prepare/monthly-batch";
        mvc.perform(post(path).header("Authorization", token).contentType("application/json")
                .content(body.formatted("2147483648", "0")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PAYMENT_AMOUNT_TOO_LARGE"));
        mvc.perform(post(path).header("Authorization", token).contentType("application/json")
                .content(body.formatted("2147483647", "0")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_SELECTION_CHANGED"));
        jdbc.update("update monthly_charge set price=2147483587 where charge_id=98419");
        mvc.perform(post(path).header("Authorization", token).contentType("application/json")
                .content(body.formatted("2147483647", "1.5")))
            .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from payment where target_type='monthly_charge' and target_id=98419",
            Integer.class)).isZero();
        verifyNoInteractions(gateways);

        var gateway = batchGateway();
        mvc.perform(post(path).header("Authorization", token).contentType("application/json")
                .content(body.formatted("2147483647", "1.00"))).andExpect(status().isOk());
        verify(gateway).ready(org.mockito.ArgumentMatchers.argThat(request ->
            request.getTotalPrice().intValueExact() == Integer.MAX_VALUE && request.getTaxFreePrice().intValueExact() == 1));
    }

    @Test
    void anOversizedBatchIsRejectedBeforeAProviderOrDatabaseWrite() {
        Integer[] ids = new Integer[16];
        for (int offset = 0; offset < ids.length; offset++) {
            ids[offset] = 98500 + offset;
            jdbc.update("""
                insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
                values (?, 1, 'rent', ?, 100, 'unpaid')
                """, ids[offset], java.time.YearMonth.of(2043, 1).plusMonths(offset).toString());
        }
        assertThatThrownBy(() -> prepareBatch(ids)).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_BATCH_TOO_LARGE));
        verifyNoInteractions(gateways);
        assertThat(jdbc.queryForObject("select count(*) from payment where target_type='monthly_charge' and target_id=98500",
            Integer.class)).isZero();
    }

    private void addCharges(int first, String month, String nextMonth) {
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st)
            values (?, 1, 'rent', ?, 40, 'unpaid'), (?, 1, 'rent', ?, 60, 'unpaid')
            """, first, month, first + 1, nextMonth);
    }

    private PaymentGateway batchGateway() {
        var gateway = mock(PaymentGateway.class);
        when(gateways.get("NAVER")).thenReturn(gateway);
        when(gateway.ready(any())).thenAnswer(call -> {
            int payment = call.<PaymentGatewayReadyRequest>getArgument(0).getPaymentId();
            return PaymentGatewayReadyResponse.builder().providerRefId("ref-" + payment)
                .redirectPcUrl("https://fixture.invalid/pay/" + payment).build();
        });
        when(gateway.refund(any())).thenAnswer(call -> PaymentGatewayRefundResponse.builder().success(true)
            .confirmedRefundPrice(call.<PaymentGatewayRefundRequest>getArgument(0).getRefundPrice()).build());
        return gateway;
    }

    private PaymentPrepareResponse prepareBatch(Integer... ids) {
        var batch = new PaymentPrepareMonthlyBatchRequest();
        batch.setChargeIds(List.of(ids));
        batch.setServiceGoodsId(2);
        batch.setProvider("NAVER");
        return payments.prepareMonthlyChargeBatch("user1", batch);
    }

    @Test
    void simultaneousRoomCheckoutRequestsReuseTheSamePaymentAndRedirect() throws Exception {
        jdbc.execute("alter table payment auto_increment = 1000000");
        int order = 98031;
        jdbc.update("insert into orders(order_id,user_id,total_price) values (?, 'user1', 7000)", order);
        var gateway = batchGateway();
        var first = new AtomicReference<PaymentPrepareResponse>();
        var second = new AtomicReference<PaymentPrepareResponse>();
        concurrently(() -> first.set(prepareOrder(order)), () -> second.set(prepareOrder(order)));
        var replay = prepareOrder(order);
        assertThat(second.get().getPaymentId()).isEqualTo(first.get().getPaymentId());
        assertThat(replay.getPaymentId()).isEqualTo(first.get().getPaymentId());
        assertThat(second.get().getRedirectPcUrl()).isEqualTo(first.get().getRedirectPcUrl());
        assertThat(replay.getRedirectPcUrl()).isEqualTo("https://fixture.invalid/pay/" + first.get().getPaymentId());
        assertThat(jdbc.queryForObject("select count(*) from payment where target_type='order' and target_id=?",
            Integer.class, order)).isOne();
        verify(gateway).ready(any());

        jdbc.update("update payment set payment_st='pending' where payment_id=?", replay.getPaymentId());
        assertThatThrownBy(() -> prepareOrder(order)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        verify(gateway).ready(any());
    }

    private PaymentPrepareResponse prepareOrder(int order) {
        var request = new PaymentPrepareRequest();
        request.setOrderId(order);
        request.setProvider("NAVER");
        request.setServiceGoodsId(1);
        return payments.prepare("user1", request);
    }

    private void expireCheckout(int payment) {
        jdbc.update("""
            update payment_intent set created_at=current_timestamp - interval 1 minute,
                updated_at=current_timestamp - interval 1 minute where payment_id=?
            """, payment);
    }

    @Test
    void reissuingTheSameReferenceRenewsOnlyTheLatestReadyCheckout() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        int order = 98035;
        jdbc.update("insert into orders(order_id,user_id,total_price) values (?, 'user1', 7000)", order);
        var gateway = batchGateway();
        var first = prepareOrder(order);
        int payment = first.getPaymentId();
        expireCheckout(payment);
        String freshUrl = "https://fixture.invalid/renewed";
        doReturn(PaymentGatewayReadyResponse.builder().providerRefId(first.getProviderRefId())
            .redirectPcUrl(freshUrl).pgReadyJson("{\"redirectPcUrl\":\"" + freshUrl + "\"}").build())
            .when(gateway).ready(any());
        for (int i = 0; i < 2; i++) {
            assertThat(prepareOrder(order).getRedirectPcUrl()).isEqualTo(freshUrl);
            assertThat(prepareOrder(order).getRedirectPcUrl()).isEqualTo(freshUrl);
            verify(gateway, times(2 + i)).ready(any());
            assertThat(jdbc.queryForObject("select count(*) from payment_intent where payment_id=?", Integer.class, payment)).isOne();
            assertThat(jdbc.queryForObject("select timestampdiff(second, created_at, updated_at) from payment_intent where payment_id=?",
                Long.class, payment)).isGreaterThanOrEqualTo(60);
            expireCheckout(payment);
        }
        jdbc.update("update payment_intent set intent_st='RETURNED' where payment_id=?", payment);
        assertThatThrownBy(() -> prepareOrder(order)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        assertThat(jdbc.queryForObject("select intent_st from payment_intent where payment_id=?", String.class, payment))
            .isEqualTo("RETURNED");
    }

    @Test
    void anOldOrUnrelatedReferenceCannotReplaceTheActiveCheckout() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        jdbc.update("insert into orders(order_id,user_id,total_price) values (98036,'user1',7000),(98037,'user1',7000)");
        var gateway = batchGateway();
        var first = prepareOrder(98036);
        var other = prepareOrder(98037);
        expireCheckout(first.getPaymentId());
        doReturn(PaymentGatewayReadyResponse.builder().providerRefId("replacement")
            .redirectPcUrl("https://fixture.invalid/replacement").build()).when(gateway).ready(any());
        assertThat(prepareOrder(98036).getProviderRefId()).isEqualTo("replacement");
        expireCheckout(first.getPaymentId());
        for (var previous : List.of(first, other)) {
            doReturn(PaymentGatewayReadyResponse.builder().providerRefId(previous.getProviderRefId())
                .redirectPcUrl("https://fixture.invalid/stale").build()).when(gateway).ready(any());
            assertThatThrownBy(() -> prepareOrder(98036)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_REVIEW_REQUIRED));
        }
        assertThat(jdbc.queryForList("select app_scheme_url from payment_intent where payment_id=? order by payment_intent_id",
            String.class, first.getPaymentId())).containsExactly(first.getRedirectPcUrl(), "https://fixture.invalid/replacement");
        assertThat(jdbc.queryForList("select app_scheme_url from payment_intent where payment_id=?",
            String.class, other.getPaymentId())).containsExactly(other.getRedirectPcUrl());
    }

    @Test
    void aCheckoutWithNoRedirectCancelsTheUnpayableOrderAndService() {
        jdbc.execute("alter table payment auto_increment = 1000000");
        int order = 98032;
        jdbc.update("insert into orders(order_id,user_id,total_price) values (?, 'user1', 7000)", order);
        jdbc.update("""
            insert into room_service_order(parent_order_id,user_id,room_id,total_price,order_st)
            select ?, 'user1',room_id,7000,'requested' from rooms order by room_id limit 1
            """, order);
        var gateway = batchGateway();
        doReturn(PaymentGatewayReadyResponse.builder().providerRefId("missing-redirect").build()).when(gateway).ready(any());
        assertThatThrownBy(() -> prepareOrder(order)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_GATEWAY_ERROR));
        assertThat(orderState(order)).isEqualTo("cancelled");
        assertThat(serviceState(order)).isEqualTo("cancelled");
        verify(gateway).ready(any());
    }

    @Test
    void legacyOrdersOutsideTheGatewayAmountRangeCannotOpenACheckout() {
        jdbc.update("insert into orders(order_id,user_id,total_price) values (98033,'user1',0),(98034,'user1',2147483648)");
        assertThatThrownBy(() -> prepareOrder(98033)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_INVALID_TARGET));
        assertThatThrownBy(() -> prepareOrder(98034)).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_AMOUNT_TOO_LARGE));
        verifyNoInteractions(gateways);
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

    private void addApprovedAtProvider(int id) throws Exception {
        addPayment(id);
        when(toss.getByOrderId("merchant-" + id)).thenReturn(json.readTree("""
            {"status":"DONE","orderId":"merchant-%d","paymentKey":"token-%d","totalAmount":100,"currency":"KRW"}
            """.formatted(id, id)));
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

    private String serviceState(int id) {
        return jdbc.queryForObject("select order_st from room_service_order where parent_order_id=?", String.class, id);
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
