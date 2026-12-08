package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.commerce.application.ProductService;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGateway;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGatewayFactory;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundResponse;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayGateway;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoCancelResponse;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayGateway;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverCancelResponse;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossClient;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossGateway;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossProperties;
import org.myweb.uniplace.domain.payment.application.gateway.toss.dto.TossCancelResponse;
import org.myweb.uniplace.global.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "storage.type=local", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "spring.config.import=optional:file:/tmp/partial-refund-test-unset.properties", "payment.reconcile.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class PartialRefundMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentGatewayFactory gateways;
    @MockitoBean NotificationService notification;
    @MockitoBean ProductService products;
    @Autowired NaverPayGateway naverGateway;
    @Autowired KakaoPayGateway kakaoGateway;
    @MockitoBean NaverPayClient naver;
    @MockitoBean KakaoPayClient kakao;
    private PaymentGateway gateway;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void setupGateway() {
        gateway = mock(PaymentGateway.class);
        when(gateways.get("fixture")).thenReturn(gateway);
        when(gateway.refund(any())).thenAnswer(call -> confirmed(call.<PaymentGatewayRefundRequest>getArgument(0).getRefundPrice()));
    }

    @Test
    void ownerAndAdminCanRefundEqualAmountsAndThenDefaultToTheRemainingBalance() throws Exception {
        int id = 98601;
        addOrder(id);
        send("/payments/refund", "user2", "user", "{\"paymentId\":98601}").andExpect(status().isForbidden());
        send("/admin/refunds/98601", "user1", "user", "{}").andExpect(status().isForbidden());
        verifyNoInteractions(gateway);

        ownerRefund(id, 300).andExpect(status().isOk()).andExpect(jsonPath("$.paymentSt").value("paid"));
        assertThat(orderState(id)).isEqualTo("paid");
        send("/admin/refunds/98601", "jinung2", "admin", "{\"refundPrice\":300}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentSt").value("paid"));
        ownerRefund(id, 401).andExpect(status().isBadRequest());
        ownerRefund(id, null).andExpect(status().isOk()).andExpect(jsonPath("$.paymentSt").value("cancelled"));
        assertThat(orderState(id)).isEqualTo("cancelled");
        assertThat(refunds(id)).containsExactly(300, 300, 400);

        var request = ArgumentCaptor.forClass(PaymentGatewayRefundRequest.class);
        verify(gateway, times(3)).refund(request.capture());
        assertThat(request.getAllValues()).extracting(call -> call.getRefundablePrice().intValueExact())
            .containsExactly(1000, 700, 400);
        assertThat(request.getAllValues()).extracting(PaymentGatewayRefundRequest::getIdempotencyKey).doesNotHaveDuplicates();
    }

    @Test
    void finalRefundReopensEveryChargeStillLinkedToThePayment() throws Exception {
        int id = 98602;
        addPayment(id, "user4", "monthly_charge", id, 2);
        addCharge(id, "2035-04", id);
        addCharge(id + 10, "2035-05", id);
        addCharge(id + 20, "2035-06", 4);
        send("/admin/refunds/98602", "jinung2", "admin", "{\"refundPrice\":250}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentSt").value("paid"));
        assertThat(chargeState(id)).isEqualTo("paid:98602");
        assertThat(chargeState(id + 10)).isEqualTo("paid:98602");

        send("/admin/refunds/98602", "jinung2", "admin", "{}").andExpect(status().isOk())
            .andExpect(jsonPath("$.data.paymentSt").value("cancelled"));
        assertThat(refunds(id)).containsExactly(250, 750);
        assertThat(chargeState(id)).isEqualTo("unpaid:none");
        assertThat(chargeState(id + 10)).isEqualTo("unpaid:none");
        assertThat(chargeState(id + 20)).isEqualTo("paid:4");
    }

    @Test
    void failedAndUnconfirmedProviderResultsLeaveTheSameRefundBalance() throws Exception {
        int id = 98603;
        addOrder(id);
        doReturn(PaymentGatewayRefundResponse.builder().success(false).build())
            .doReturn(PaymentGatewayRefundResponse.builder().success(true).build())
            .doReturn(confirmed(BigDecimal.valueOf(201)))
            .doThrow(new IllegalStateException("synthetic transport failure"))
            .doReturn(confirmed(BigDecimal.valueOf(200)))
            .when(gateway).refund(any());
        for (int attempt = 0; attempt < 4; attempt++) {
            ownerRefund(id, 200).andExpect(status().isBadGateway());
            assertThat(jdbc.queryForObject("select count(*) from payment_refund where payment_id=?", Integer.class, id)).isZero();
            assertThat(jdbc.queryForObject("select payment_st from payment where payment_id=?", String.class, id)).isEqualTo("paid");
            assertThat(orderState(id)).isEqualTo("paid");
        }
        ownerRefund(id, 200).andExpect(status().isOk()).andExpect(jsonPath("$.paymentSt").value("paid"));
        assertThat(refunds(id)).containsExactly(200);
        var request = ArgumentCaptor.forClass(PaymentGatewayRefundRequest.class);
        verify(gateway, times(5)).refund(request.capture());
        assertThat(request.getAllValues()).extracting(PaymentGatewayRefundRequest::getIdempotencyKey)
            .containsOnly("refund-98603-1000-200");
    }

    @Test
    void itemRefundRestoresSelectedInventoryAndClosesTheOrderAtTheConfirmedTotal() throws Exception {
        int id = 98604;
        addOrder(id);
        jdbc.update("""
            insert into order_items (order_item_id, order_id, prod_id, building_id, order_quantity, order_price)
            values (98604, 98604, 1, 1, 2, 400), (98605, 98604, 2, 1, 3, 600)
            """);
        send("/admin/refunds/98604/order", "jinung2", "admin", """
            {"refundReason":"fixture","restoreStock":true,"refundItems":[{"orderItemId":98604},{"orderItemId":98604}]}
            """).andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentSt").value("paid"));
        assertThat(refunds(id)).containsExactly(400);
        verify(products).restoreBuildingStock(1, 1, 2);
        verify(products, never()).restoreBuildingStock(2, 1, 3);

        send("/admin/refunds/98604/order", "jinung2", "admin", "{\"refundReason\":\"fixture\",\"restoreStock\":true}")
            .andExpect(status().isBadRequest());
        send("/admin/refunds/98604/order", "jinung2", "admin", """
            {"refundReason":"fixture","restoreStock":true,"refundItems":[{"orderItemId":98605}]}
            """).andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentSt").value("cancelled"));
        assertThat(refunds(id)).containsExactly(400, 600);
        assertThat(orderState(id)).isEqualTo("cancelled");
        verify(products).restoreBuildingStock(2, 1, 3);
    }

    @Test
    void providerAdaptersRequireEvidenceOfTheSpecificPartialCancellation() {
        var request = PaymentGatewayRefundRequest.builder().paymentId(98605).providerPaymentId("fixture-token")
            .orderNo("fixture-order").refundPrice(BigDecimal.valueOf(300)).refundablePrice(BigDecimal.valueOf(1000))
            .originalTotalPrice(BigDecimal.valueOf(1000)).idempotencyKey("fixture-cancellation-key").build();
        var toss = mock(TossClient.class);
        var properties = new TossProperties();
        properties.setSecret_key("synthetic-toss-key");
        var tossGateway = new TossGateway(toss, properties, json);
        when(toss.getByOrderId("fixture-order")).thenReturn(json.readTree("""
            {"paymentKey":"fixture-token","orderId":"fixture-order","balanceAmount":1000}
            """));
        when(toss.cancel(eq("fixture-token"), any(), eq("fixture-cancellation-key"))).thenReturn(json.readValue("""
            {"paymentKey":"fixture-token","orderId":"fixture-order","status":"PARTIAL_CANCELED","balanceAmount":700}
            """, TossCancelResponse.class));
        assertThat(tossGateway.refund(request).getConfirmedRefundPrice()).isEqualByComparingTo("300");
        when(toss.getByOrderId("fixture-order")).thenReturn(json.readTree("""
            {"paymentKey":"fixture-token","orderId":"fixture-order","balanceAmount":700}
            """));
        assertThat(tossGateway.refund(request).isSuccess()).isFalse();
        verify(toss).cancel(eq("fixture-token"), any(), eq("fixture-cancellation-key"));

        when(naver.cancel(any())).thenReturn(
            json.readValue("{\"code\":\"Success\",\"body\":{\"paymentId\":\"fixture-token\",\"totalRestAmount\":700}}", NaverCancelResponse.class),
            json.readValue("{\"code\":\"CancelNotComplete\"}", NaverCancelResponse.class));
        assertThat(naverGateway.refund(request).getConfirmedRefundPrice()).isEqualByComparingTo("300");
        assertThat(naverGateway.refund(request).isSuccess()).isFalse();
        verify(naver, never()).getHistoryByPaymentId(any(), any());

        when(kakao.cancel(any())).thenReturn(json.readValue("""
            {"tid":"fixture-token","status":"PART_CANCEL_PAYMENT","approved_cancel_amount":{"total":300},"cancel_available_amount":{"total":700}}
            """, KakaoCancelResponse.class));
        assertThat(kakaoGateway.refund(request).getConfirmedRefundPrice()).isEqualByComparingTo("300");
        when(kakao.cancel(any())).thenReturn(json.readValue("""
            {"tid":"fixture-token","status":"PART_CANCEL_PAYMENT","approved_cancel_amount":{"total":200},"cancel_available_amount":{"total":700}}
            """, KakaoCancelResponse.class));
        assertThat(kakaoGateway.refund(request).isSuccess()).isFalse();
    }

    private static PaymentGatewayRefundResponse confirmed(BigDecimal amount) {
        return PaymentGatewayRefundResponse.builder().success(true).confirmedRefundPrice(amount).build();
    }

    private void addOrder(int id) {
        addPayment(id, "user1", "order", id, 1);
        jdbc.update("insert into orders (order_id, user_id, order_st, total_price, payment_id) values (?, 'user1', 'paid', 1000, ?)", id, id);
    }

    private void addPayment(int id, String owner, String target, int targetId, int serviceGoods) {
        jdbc.update("""
            insert into payment (payment_id, user_id, service_goods_id, target_type, target_id, total_price,
                captured_price, provider, provider_payment_id, merchant_uid, payment_st)
            values (?, ?, ?, ?, ?, 1200, 1000, 'fixture', ?, ?, 'paid')
            """, id, owner, serviceGoods, target, targetId, "token-" + id, "merchant-" + id);
    }

    private void addCharge(int id, String month, int payment) {
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price, charge_st, payment_id)
            values (?, 4, 'rent', ?, 500, 'paid', ?)
            """, id, month, payment);
    }

    private String orderState(int id) {
        return jdbc.queryForObject("select order_st from orders where order_id=?", String.class, id);
    }

    private String chargeState(int id) {
        return jdbc.queryForObject("select concat(charge_st, ':', coalesce(payment_id, 'none')) from monthly_charge where charge_id=?",
            String.class, id);
    }

    private List<Integer> refunds(int id) {
        return jdbc.queryForList("select refund_price from payment_refund where payment_id=? and refund_st='done' order by refund_id",
            Integer.class, id);
    }

    private ResultActions ownerRefund(int id, Integer amount) throws Exception {
        String body = amount == null ? "{\"paymentId\":%d}".formatted(id)
            : "{\"paymentId\":%d,\"refundPrice\":%d}".formatted(id, amount);
        return send("/payments/refund", "user1", "user", body);
    }

    private ResultActions send(String path, String user, String role, String request) throws Exception {
        return mvc.perform(post(path).header("Authorization", "Bearer " + jwt.createAccessToken(user, role))
            .contentType(MediaType.APPLICATION_JSON).content(request));
    }
}
