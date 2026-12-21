package org.myweb.uniplace.domain.ai.api;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.OrderFormNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "ai.internal.token=fixture-receiver-token", "storage.type=local",
        "spring.mail.username=receiver@example.invalid", "spring.mail.password=fixture",
        "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/uniplace-receiver-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class OrderFormNotificationMySqlTest {
    private static final String TOKEN = "fixture-receiver-token";
    private static final String ADMIN = "order-receiver";
    private static final String REQUEST = "a".repeat(32);
    private static final String ACTION = "b".repeat(64);

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderFormNotificationService notifications;
    @Autowired private TransactionTemplate transactions;

    @BeforeAll
    static void createAccounts(@Autowired JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role, user_st)
            VALUES ('order-receiver', 'Admin', 'receiver@example.invalid', 'fixture', '2000-01-01', '01099990101', 'admin', 'active'),
                   ('order-tenant', 'Tenant', 'tenant@example.invalid', 'fixture', '2000-01-01', '01099990102', 'tenant', 'active'),
                   ('order-inactive', 'Inactive', 'inactive@example.invalid', 'fixture', '2000-01-01', '01099990103', 'admin', 'inactive')
            """);
    }

    @Test
    void requiresTheInternalCallerAndAnActiveAdministrator() throws Exception {
        String action = "c".repeat(64);
        String request = "2".repeat(32);
        accept(null, ADMIN, action, request).andExpect(status().isUnauthorized());
        accept("incorrect", ADMIN, action, request).andExpect(status().isUnauthorized());
        accept(TOKEN, ADMIN, "invalid", request).andExpect(status().isBadRequest());
        accept(TOKEN, ADMIN, action, "invalid").andExpect(status().isBadRequest());
        for (String owner : new String[]{"order-tenant", "order-inactive", "order-missing", "ORDER-RECEIVER"}) {
            accept(TOKEN, owner, action, request).andExpect(status().isForbidden());
        }
        assertThat(receipts(action)).isZero();
    }

    @Test
    void concurrentDeliveriesAndLostAcknowledgementsCreateOneNoticeEvenIfLaterDeleted() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                start.await();
                accepted(ACTION, REQUEST);
                return null;
            })).toList();
            start.countDown();
            for (var attempt : attempts) {
                attempt.get(20, TimeUnit.SECONDS);
            }
        }
        assertThat(receipts(ACTION)).isOne();
        assertThat(notices(REQUEST)).isOne();
        accept(TOKEN, ADMIN, ACTION, "d".repeat(32)).andExpect(status().isConflict());
        accept(TOKEN, ADMIN, "e".repeat(64), REQUEST).andExpect(status().isConflict());
        assertThat(jdbc.update("DELETE FROM notification WHERE receiver_id = ? AND url_path = ?", ADMIN, link(REQUEST))).isOne();
        accepted(ACTION, REQUEST);
        assertThat(notices(REQUEST)).isZero();
        assertThat(receipts(ACTION)).isOne();
    }

    @Test
    void aRolledBackNoticeLeavesTheRequestOpenForRetry() throws Exception {
        String action = "f".repeat(64);
        String request = "1".repeat(32);
        transactions.executeWithoutResult(tx -> {
            notifications.accept(action, request, ADMIN);
            assertThat(notices(request)).isOne();
            assertThat(receipts(action)).isOne();
            tx.setRollbackOnly();
        });
        assertThat(notices(request)).isZero();
        assertThat(receipts(action)).isZero();
        accepted(action, request);
        assertThat(notices(request)).isOne();
        assertThat(receipts(action)).isOne();
    }

    private void accepted(String action, String request) throws Exception {
        accept(TOKEN, ADMIN, action, request)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.actionId").value(action))
                .andExpect(jsonPath("$.status").value("accepted"));
    }

    private ResultActions accept(String token, String owner, String action, String request) throws Exception {
        var call = post("/v1/ai/order-notifications").contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"actionId":"%s","requestId":"%s","ownerId":"%s"}
                    """.formatted(action, request, owner));
        if (token != null) {
            call.header("X-Internal-Token", token);
        }
        return mvc.perform(call);
    }

    private String link(String request) {
        return "/admin/roomservice?orderRequestId=" + request;
    }

    private int notices(String request) {
        return jdbc.queryForObject("""
            SELECT COUNT(*) FROM notification WHERE receiver_id = ? AND code = 'ORDER_FORM_READY' AND url_path = ?
            """, Integer.class, ADMIN, link(request));
    }

    private int receipts(String action) {
        return jdbc.queryForObject("""
            SELECT COUNT(*) FROM ai_order_notification_receipt WHERE action_id = ? AND delivered_at IS NOT NULL
            """, Integer.class, action);
    }
}
