package org.myweb.uniplace.domain.commerce.application;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.payment.application.PaymentService;
import org.myweb.uniplace.global.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "storage.type=local", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "billing.notice-cron=-", "contract.status-transition-cron=-", "payment.reconcile.enabled=false",
    "spring.config.import=optional:file:/tmp/room-checkout-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class RoomCheckoutMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final AtomicInteger IDS = new AtomicInteger(916000);
    private static final String KEY = "room-checkout-00000001";
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired ObjectMapper json;
    @Autowired PaymentService payments;
    @MockitoBean NotificationService notices;

    private int id;
    private String user;
    private String owner;
    private String admin;
    private int room;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void fixtures() {
        id = IDS.incrementAndGet();
        user = "buyer" + id;
        jdbc.update("""
            insert into users(user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role)
            values (?, 'Buyer', ?, 'fixture', '2000-01-01', ?, 'tenant')
            """, user, user + "@example.invalid", "01077" + id);
        room = jdbc.queryForObject("select min(room_id) from rooms where building_id=1", Integer.class);
        jdbc.update("""
            insert into contract(contract_id,user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                 contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            values (?,?,?,'2020-01-01','2099-12-31',100,1,'active','test','000','test','test')
            """, id, user, room);
        jdbc.update("""
            insert into product(prod_id,prod_nm,prod_price,prod_stock,code,prod_desc)
            select ?,?,3500,10,code,'test' from product order by prod_id limit 1
            """, id, "fixture-" + id);
        jdbc.update("insert into product_building_stock(prod_id,building_id,stock) values (?,1,10)", id);
        owner = bearer(user, "tenant");
        admin = bearer("jinung2", "admin");
    }

    @Test
    void duplicateSubmissionsAndALostResponseKeepOneOrderAndOneStockReservation() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return create(); });
            var second = pool.submit(() -> { start.await(); return create(); });
            start.countDown();
            int order = first.get(15, TimeUnit.SECONDS);
            assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo(order);
            assertThat(stock()).isEqualTo(8);
            submit(request(KEY, 3, 10500)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ORDER_REQUEST_CONFLICT"));
            submit(request(KEY, 2, 7000).replace("front desk", "door")).andExpect(status().isConflict());
            mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner))
                .andExpect(status().isOk());
            submit(request(KEY, 2, 7000)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(order)).andExpect(jsonPath("$.data.orderSt").value("cancelled"));
            assertThat(stock()).isEqualTo(10);
        }
    }

    @Test
    void staleAdminStockEditsCannotUndoAnOrderOrItsCancellation() throws Exception {
        int order = create();
        editStock(admin, 1, "{\"stock\":15,\"expectedStock\":10}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("STOCK_CHANGED"));
        assertThat(stock()).isEqualTo(8);
        mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner)).andExpect(status().isOk());
        editStock(admin, 1, "{\"stock\":0,\"expectedStock\":8}").andExpect(status().isConflict());
        assertThat(stock()).isEqualTo(10);
        editStock(admin, 1, "{\"stock\":0,\"expectedStock\":10}").andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stock").value(0));
        editStock(admin, 1, "{\"stock\":1,\"expectMissing\":true}").andExpect(status().isConflict());
        editStock(admin, 1, "{\"stock\":5,\"expectedStock\":0}").andExpect(status().isOk());
        assertThat(stock()).isEqualTo(5);
    }

    @Test
    void stockEditsRequireCurrentAdminRightsAndExactNonNegativeIntegers() throws Exception {
        String revoked = bearer(user, "admin");
        for (String token : List.of(owner, revoked)) {
            editStock(token, 1, "{\"stock\":0}").andExpect(status().isForbidden());
            mvc.perform(get("/admin/products").header("Authorization", token)).andExpect(status().isForbidden());
        }
        for (String body : List.of("{\"stock\":-1}", "{\"stock\":1.5}", "{\"stock\":2147483648}",
                "{\"stock\":0,\"expectedStock\":-1}", "{\"stock\":0,\"expectedStock\":10.5}",
                "{\"stock\":0,\"expectedStock\":10,\"expectMissing\":true}")) {
            editStock(admin, 1, body).andExpect(status().isBadRequest());
        }
        editStock(admin, 2147483647, "{\"stock\":1,\"expectMissing\":true}").andExpect(status().isNotFound());
        assertThat(stock()).isEqualTo(10);
        editStock(admin, 1, "{\"stock\":11}").andExpect(status().isOk());
        assertThat(stock()).isEqualTo(11);
        mvc.perform(get("/products")).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }

    @Test
    void concurrentFirstStockEntriesCreateOneBuildingRowAndReportAConflict() throws Exception {
        editStock(admin, 2, "{\"stock\":4,\"expectedStock\":0}").andExpect(status().isConflict());
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await();
                return httpStatus(editStock(admin, 2, "{\"stock\":4,\"expectMissing\":true}"));
            });
            var second = pool.submit(() -> {
                start.await();
                return httpStatus(editStock(admin, 2, "{\"stock\":7,\"expectMissing\":true}"));
            });
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.queryForObject("select stock from product_building_stock where prod_id=? and building_id=2",
            Integer.class, id)).isIn(4, 7);
        assertThat(stock()).isEqualTo(10);
    }

    private ResultActions editStock(String token, int building, String body) throws Exception {
        return mvc.perform(put("/admin/products/{product}/building-stocks/{building}", id, building)
            .header("Authorization", token).contentType("application/json").content(body));
    }

    @Test
    void cartRefusesInvalidQuantitiesMissingStockAndUnavailableProducts() throws Exception {
        single(1, 0).andExpect(status().isBadRequest());
        single(1, -2).andExpect(status().isBadRequest());
        single(2, 1).andExpect(status().isConflict());
        jdbc.update("update product set prod_st='sold_out' where prod_id=?", id);
        single(1, 1).andExpect(status().isConflict());
        jdbc.update("update product set prod_st='on_sale',prod_price=1073741824 where prod_id=?", id);
        single(1, 2).andExpect(status().isBadRequest());
        assertThat(cart().path("items").size()).isZero();
        assertThat(stock()).isEqualTo(10);
    }

    @Test
    void concurrentLegacyAddsShareOneCartWithoutOverselling() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return httpStatus(single(1, 6)); });
            var second = pool.submit(() -> { start.await(); return httpStatus(single(1, 6)); });
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.queryForObject("select count(*) from cart where user_id=?", Integer.class, user)).isOne();
        var data = cart();
        assertThat(data.path("totalQuantity").intValue()).isEqualTo(6);
        int item = data.path("items").get(0).path("cartItemId").intValue();
        changeCart(item, 0, null).andExpect(status().isBadRequest());
        changeCart(item, 10, null).andExpect(status().isOk());
        single(1, Integer.MAX_VALUE).andExpect(status().isConflict());
        jdbc.update("delete from product_building_stock where prod_id=?", id);
        changeCart(item, 1, null).andExpect(status().isConflict());
        mvc.perform(delete("/cart/items/{id}", item).header("Authorization", owner)).andExpect(status().isOk());
    }

    @Test
    void batchChecksTheEntireSelectionBeforeReplacingAnotherBuilding() throws Exception {
        single(1, 2).andExpect(status().isOk());
        var before = cart();
        String revision = before.path("cartRevision").asString();
        jdbc.update("insert into product_building_stock(prod_id,building_id,stock) values (?,2,5)", id);
        int other = IDS.incrementAndGet();
        jdbc.update("""
            insert into product(prod_id,prod_nm,prod_price,prod_stock,code,prod_desc)
            select ?,?,500,1,code,'test' from product where prod_id=?
            """, other, "other-" + other, id);
        jdbc.update("insert into product_building_stock(prod_id,building_id,stock) values (?,2,1)", other);
        String lines = line(id, 2) + "," + line(other, 1);
        batch(2, lines, revision, false).andExpect(status().isConflict());
        batch(2, line(id, 2) + "," + line(other, 2), revision, true).andExpect(status().isConflict());
        batch(2, line(id, 2) + "," + line(id, 2), revision, true).andExpect(status().isBadRequest());
        batch(2, lines, "", true).andExpect(status().isBadRequest());
        assertThat(cart()).isEqualTo(before);
        batch(2, lines, revision, true).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalQuantity").value(3))
            .andExpect(jsonPath("$.data.totalAmount").value(7500));
        batch(2, lines, revision, true).andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("CART_CHANGED"));
        assertThat(cart().path("items").size()).isEqualTo(2);
        assertThat(stock()).isEqualTo(10);
    }

    @Test
    void lostBatchResponseAndStaleTabEditsCannotDuplicateOrEraseItems() throws Exception {
        String empty = cart().path("cartRevision").asString();
        batch(1, line(id, 1), empty, false).andExpect(status().isOk());
        batch(1, line(id, 1), empty, false).andExpect(status().isConflict());
        var first = cart();
        String revision = first.path("cartRevision").asString();
        int item = first.path("items").get(0).path("cartItemId").intValue();
        batch(1, line(id, 2), revision, false).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalQuantity").value(3));
        changeCart(item, 7, revision).andExpect(status().isConflict());
        mvc.perform(delete("/cart/items/{id}", item).header("Authorization", owner)
            .param("expectedRevision", revision)).andExpect(status().isConflict());
        clearCart(revision).andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CART_CHANGED"));
        var changed = cart();
        assertThat(changed.path("totalQuantity").intValue()).isEqualTo(3);
        clearCart(changed.path("cartRevision").asString()).andExpect(status().isOk());
        String cleared = cart().path("cartRevision").asString();
        batch(1, line(id, 1), cleared, false).andExpect(status().isOk());
        mvc.perform(delete("/cart/clear").header("Authorization", owner)).andExpect(status().isOk());
        batch(1, line(id, 1), cleared, false).andExpect(status().isConflict());
        assertThat(cart().path("totalQuantity").intValue()).isZero();
    }

    @Test
    void checkoutChecksCartLinesAndRevisionBeforeReservingStock() throws Exception {
        single(1, 2).andExpect(status().isOk());
        var initial = cart();
        String revision = initial.path("cartRevision").asString();
        String checkout = checkout(KEY, revision);
        submit(checkout.replace("\"orderQuantity\":2", "\"orderQuantity\":1")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("CART_CHANGED"));
        int item = initial.path("items").get(0).path("cartItemId").intValue();
        changeCart(item, 3, revision).andExpect(status().isOk());
        changeCart(item, 2, cart().path("cartRevision").asString()).andExpect(status().isOk());
        submit(checkout).andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CART_CHANGED"));
        assertThat(stock()).isEqualTo(10);
        assertThat(jdbc.queryForObject("select count(*) from orders where user_id=?", Integer.class, user)).isZero();
    }

    @Test
    void twoTabsWithDifferentKeysReserveOneOrderAndOnlyCancellationReopensTheSameCart() throws Exception {
        single(1, 2).andExpect(status().isOk());
        String revision = cart().path("cartRevision").asString();
        String firstRequest = checkout(KEY, revision);
        String secondRequest = checkout(KEY + "2", revision);
        var start = new CountDownLatch(1);
        String winningRequest;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return httpStatus(submit(firstRequest)); });
            var second = pool.submit(() -> { start.await(); return httpStatus(submit(secondRequest)); });
            start.countDown();
            int firstStatus = first.get(15, TimeUnit.SECONDS);
            assertThat(List.of(firstStatus, second.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
            winningRequest = firstStatus == 200 ? firstRequest : secondRequest;
        }
        int order = jdbc.queryForObject("select order_id from orders where user_id=?", Integer.class, user);
        assertThat(stock()).isEqualTo(8);
        submit(checkout(KEY + "3", revision)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("ORDER_REQUEST_CONFLICT"));
        mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner)).andExpect(status().isOk());
        assertThat(stock()).isEqualTo(10);
        String retry = checkout(KEY + "3", revision);
        submit(retry).andExpect(status().isOk());
        clearCart(revision).andExpect(status().isOk());
        submit(winningRequest).andExpect(status().isOk()).andExpect(jsonPath("$.data.orderId").value(order))
            .andExpect(jsonPath("$.data.orderSt").value("cancelled"));
        submit(retry).andExpect(status().isOk()).andExpect(jsonPath("$.data.orderSt").value("ordered"));
        assertThat(stock()).isEqualTo(8);
    }

    @Test
    void checkoutRechecksTheDisplayedTotalAndCartShowsTheNewPrice() throws Exception {
        mvc.perform(post("/cart/items").header("Authorization", owner).contentType("application/json")
            .content("{\"prodId\":" + id + ",\"buildingId\":1,\"quantity\":2}")).andExpect(status().isOk());
        jdbc.update("update product set prod_price=4000 where prod_id=?", id);
        mvc.perform(get("/cart").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalAmount").value(8000)).andExpect(jsonPath("$.data.items[0].orderPrice").value(4000));
        submit(request(KEY, 2, 7000)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("ORDER_SELECTION_CHANGED"));
        assertThat(stock()).isEqualTo(10);
        submit(request(KEY, 2, 8000)).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalPrice").value(8000));
        assertThat(stock()).isEqualTo(8);
    }

    @Test
    void refusesInvalidAmountsAndSoldOutProductsBeforeReservingStock() throws Exception {
        submit(request("bad key", 2, 7000)).andExpect(status().isBadRequest());
        submit(request(KEY, 2, 7000).replace("7000", "7000.5")).andExpect(status().isBadRequest());
        jdbc.update("update product set prod_st='sold_out' where prod_id=?", id);
        submit(request(KEY, 2, 7000)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("PRODUCT_409_2"));
        jdbc.update("update product set prod_st='on_sale',prod_price=1073741824 where prod_id=?", id);
        submit(request(KEY, 2, 2147483648L)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("PAYMENT_AMOUNT_TOO_LARGE"));
        assertThat(stock()).isEqualTo(10);
        assertThat(jdbc.queryForObject("select count(*) from orders where user_id=?", Integer.class, user)).isZero();
    }

    @Test
    void oldClientsMayStillCreateOrdersWithoutAKeyOrPrice() throws Exception {
        var data = json.readTree(request(KEY, 2, 7000)).deepCopy();
        var legacy = (tools.jackson.databind.node.ObjectNode) data;
        legacy.remove("idempotencyKey");
        legacy.remove("expectedTotalPrice");
        for (int i = 0; i < 2; i++) submit(legacy.toString()).andExpect(status().isOk());
        assertThat(stock()).isEqualTo(6);
    }

    @Test
    void roomCancellationChecksOwnershipAndReleasesStockOnceAcrossBothRoutes() throws Exception {
        int order = create(), service = serviceId(order);
        String path = "/room-services/" + service + "/cancel";
        mvc.perform(patch(path).header("Authorization", bearer("user1", "tenant"))).andExpect(status().isForbidden());
        mvc.perform(patch(path).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.orderSt").value("cancelled"));
        mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner)).andExpect(status().isOk());
        assertThat(stock()).isEqualTo(10);
        assertThat(state(order)).isEqualTo("cancelled/cancelled");
    }

    @ParameterizedTest
    @ValueSource(strings = {"paid", "pending", "disputed"})
    void paymentCannotBeUndoneByChangingTheDeliveryState(String payment) throws Exception {
        int order = create(), service = serviceId(order);
        attach(order, payment);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").value(payment))
            .andExpect(jsonPath("$.data[0].roomServiceOrders[0].paymentSt").value(payment));
        mvc.perform(get("/orders/{id}", order).header("Authorization", owner))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentSt").value(payment))
            .andExpect(jsonPath("$.data.roomServiceOrders[0].paymentSt").value(payment));
        submit(request(KEY, 2, 7000)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.roomServiceOrders[0].paymentSt").value(payment));
        int expected = payment.equals("paid") ? 400 : 409;
        mvc.perform(patch("/room-services/{id}/cancel", service).header("Authorization", owner))
            .andExpect(status().is(expected));
        change(service, "cancelled", admin).andExpect(status().is(expected));
        mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner)).andExpect(status().is(expected));
        assertThat(stock()).isEqualTo(8);
        assertThat(state(order)).isEqualTo(payment.equals("paid") ? "paid/requested" : "ordered/requested");
    }

    @Test
    void historyKeepsAnUnresolvedApprovalAheadOfNewerAttemptsUntilPaymentIsConfirmed() throws Exception {
        int order = create();
        attach(order, "pending");
        jdbc.update("update payment set payment_st='ready' where payment_id=?", id);
        jdbc.update("""
            insert into payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,provider,merchant_uid,payment_st)
            values (?,?,1,'order',?,7000,'KAKAO',?,'ready')
            """, id + 1000000, user, order, "later-" + id);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").value("pending"))
            .andExpect(jsonPath("$.data[0].paymentId").doesNotExist())
            .andExpect(jsonPath("$.data[0].roomServiceOrders[0].paymentProvider").value("TOSS"));
        mvc.perform(get("/room-services/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").value("pending"));
        jdbc.update("update payment set payment_st='paid', captured_price=7000 where payment_id=?", id + 1000000);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").value("paid"))
            .andExpect(jsonPath("$.data[0].roomServiceOrders[0].paymentProvider").value("KAKAO"));
        mvc.perform(get("/orders/{id}", order).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.paymentSt").value("paid"));
        assertThat(stock()).isEqualTo(8);
    }

    @Test
    void historyReportsPendingEvenWhenALegacyOrderHasNoDeliveryRow() throws Exception {
        int order = create();
        attach(order, "pending");
        jdbc.update("delete from room_service_order where parent_order_id=?", order);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").value("pending"))
            .andExpect(jsonPath("$.data[0].roomServiceOrders").isEmpty());
        mvc.perform(get("/orders/{id}", order).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.paymentSt").value("pending"));
    }

    @Test
    void historyIgnoresOtherAccountsAndOtherTargetsEvenWithAnExplicitLink() throws Exception {
        int order = create();
        attach(order, "ready");
        jdbc.update("update payment set user_id='user1' where payment_id=?", id);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").doesNotExist())
            .andExpect(jsonPath("$.data[0].roomServiceOrders[0].paymentProvider").doesNotExist());
        jdbc.update("update orders set payment_id=? where order_id=?", id, order);
        jdbc.update("update payment set user_id=?, target_type='monthly_charge' where payment_id=?", user, id);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentSt").doesNotExist())
            .andExpect(jsonPath("$.data[0].paymentId").doesNotExist())
            .andExpect(jsonPath("$.data[0].roomServiceOrders[0].paymentSt").doesNotExist());
        mvc.perform(get("/orders/{id}", order).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.paymentId").doesNotExist());
        jdbc.update("update payment set target_type='order', payment_st='paid', captured_price=7000 where payment_id=?", id);
        mvc.perform(get("/orders/me").header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentId").value(id))
            .andExpect(jsonPath("$.data[0].paymentSt").value("paid"));
    }

    @Test
    void onlyCurrentAdminsCanLookUpAndDeliverAPaidOrder() throws Exception {
        int order = create(), service = serviceId(order);
        String path = "/admin/room-services/" + service;
        String revoked = bearer(user, "admin");
        for (String url : List.of(path, "/admin/room-services", "/admin/orders")) {
            mvc.perform(get(url).header("Authorization", revoked)).andExpect(status().isForbidden());
        }
        mvc.perform(get(path).header("Authorization", admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.parentOrderId").value(order));
        change(service, "paid", admin).andExpect(status().isBadRequest());
        change(service, "delivered", admin).andExpect(status().isBadRequest());
        attach(order, "paid");
        change(service, "delivered", revoked).andExpect(status().isForbidden());
        change(service, "delivered", admin).andExpect(status().isOk());
        change(service, "requested", admin).andExpect(status().isBadRequest());
        change(service, "cancelled", admin).andExpect(status().isBadRequest());
        assertThat(state(order)).isEqualTo("paid/delivered");
    }

    @Test
    void unrelatedPaymentCannotAuthorizeDeliveryOrLeakProviderDetails() throws Exception {
        int order = create(), service = serviceId(order);
        attach(order, "paid");
        jdbc.update("update payment set target_id=target_id+100 where payment_id=?", id);
        mvc.perform(get("/admin/room-services/{id}", service).header("Authorization", admin))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentProvider").doesNotExist())
            .andExpect(jsonPath("$.data.paymentSt").doesNotExist());
        change(service, "delivered", admin).andExpect(status().isBadRequest());
        assertThat(state(order)).isEqualTo("paid/requested");
    }

    @Test
    void simultaneousAdministrativeAndCustomerCancellationsOnlyReturnStockOnce() throws Exception {
        int order = create(), service = serviceId(order);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await();
                return change(service, "cancelled", admin);
            });
            var second = pool.submit(() -> {
                start.await();
                return mvc.perform(patch("/orders/{id}/cancel", order).header("Authorization", owner));
            });
            start.countDown();
            first.get(15, TimeUnit.SECONDS).andExpect(status().isOk());
            second.get(15, TimeUnit.SECONDS).andExpect(status().isOk());
        }
        assertThat(stock()).isEqualTo(10);
        assertThat(state(order)).isEqualTo("cancelled/cancelled");
    }

    @Test
    void administrativeCancellationClosesTheOrderAndReleasesOnlyItsStock() throws Exception {
        int order = create(), service = serviceId(order);
        change(service, "cancelled", admin).andExpect(status().isOk());
        assertThat(stock()).isEqualTo(10);
        assertThat(state(order)).isEqualTo("cancelled/cancelled");
    }

    @Test
    void repeatedFailedCallbacksReleaseStockWithoutReopeningTheOrder() throws Exception {
        int order = create();
        attach(order, "ready");
        for (int i = 0; i < 2; i++) payments.failFromCallback(id, "fixture-" + id, "declined", "fixture");
        assertThat(state(order)).isEqualTo("failed/failed");
        assertThat(stock()).isEqualTo(10);
        mvc.perform(post("/payments/retry").header("Authorization", owner).contentType("application/json")
            .content("{\"paymentId\":" + id + "}")).andExpect(status().isBadRequest());
    }

    private tools.jackson.databind.JsonNode cart() throws Exception {
        var result = mvc.perform(get("/cart").header("Authorization", owner)).andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private int httpStatus(ResultActions request) {
        return request.andReturn().getResponse().getStatus();
    }

    private String line(int product, int quantity) {
        return "{\"prodId\":" + product + ",\"quantity\":" + quantity + "}";
    }

    private ResultActions single(int building, int quantity) throws Exception {
        return mvc.perform(post("/cart/items").header("Authorization", owner).contentType("application/json")
            .content("{\"buildingId\":" + building + ",\"prodId\":" + id + ",\"quantity\":" + quantity + "}"));
    }

    private ResultActions batch(int building, String lines, String revision, boolean replace) throws Exception {
        return mvc.perform(post("/cart/items/batch").header("Authorization", owner).contentType("application/json")
            .content("""
                {"buildingId":%d,"items":[%s],"expectedRevision":"%s","replaceExisting":%s}
                """.formatted(building, lines, revision, replace)));
    }

    private ResultActions clearCart(String revision) throws Exception {
        return mvc.perform(delete("/cart/clear").header("Authorization", owner).param("expectedRevision", revision));
    }

    private ResultActions changeCart(int item, int quantity, String revision) throws Exception {
        return mvc.perform(patch("/cart/items/{id}", item).header("Authorization", owner).contentType("application/json")
            .content("{\"quantity\":" + quantity + (revision == null ? "" : ",\"expectedRevision\":\"" + revision + "\"") + "}"));
    }

    private void attach(int order, String payment) {
        jdbc.update("""
            insert into payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,captured_price,
                                provider,merchant_uid,payment_st,approval_requested_at)
            values (?,?,1,'order',?,7000,?,'TOSS',?,?,?)
            """, id, user, order, "paid".equals(payment) ? 7000 : 0, "fixture-" + id, payment,
            "pending".equals(payment) ? java.sql.Timestamp.valueOf("2026-01-01 12:00:00") : null);
        if ("paid".equals(payment)) {
            jdbc.update("update orders set order_st='paid',payment_id=? where order_id=?", id, order);
        }
    }

    private String state(int order) {
        return jdbc.queryForObject("""
            select concat(o.order_st,'/',s.order_st) from orders o join room_service_order s on s.parent_order_id=o.order_id
             where o.order_id=?
            """, String.class, order);
    }

    private int stock() {
        return jdbc.queryForObject("select stock from product_building_stock where prod_id=? and building_id=1", Integer.class, id);
    }

    private int serviceId(int order) {
        return jdbc.queryForObject("select order_id from room_service_order where parent_order_id=?", Integer.class, order);
    }

    private String bearer(String account, String role) {
        return "Bearer " + jwt.createAccessToken(account, role);
    }

    private ResultActions change(int service, String state, String token) throws Exception {
        return mvc.perform(patch("/admin/room-services/{id}/status", service).header("Authorization", token)
            .contentType("application/json").content("{\"orderSt\":\"" + state + "\"}"));
    }

    private String request(String key, int quantity, long expected) {
        return """
            {"roomId":%d,"buildingId":1,"roomServiceDesc":"front desk","idempotencyKey":"%s",
             "expectedTotalPrice":%d,"items":[{"prodId":%d,"orderQuantity":%d}]}
            """.formatted(room, key, expected, id, quantity);
    }

    private String checkout(String key, String revision) {
        return request(key, 2, 7000).replace("\"items\"", "\"expectedCartRevision\":\"" + revision + "\",\"items\"");
    }

    private ResultActions submit(String data) throws Exception {
        return mvc.perform(post("/orders").header("Authorization", owner).contentType("application/json").content(data));
    }

    private int create() throws Exception {
        var result = submit(request(KEY, 2, 7000)).andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).path("data").path("orderId").intValue();
    }
}
