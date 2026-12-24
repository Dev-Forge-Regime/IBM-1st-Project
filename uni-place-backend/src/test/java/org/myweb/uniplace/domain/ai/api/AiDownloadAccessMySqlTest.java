package org.myweb.uniplace.domain.ai.api;

import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.global.security.JwtProvider;
import org.myweb.uniplace.domain.file.application.AiDocumentAccess;
import org.myweb.uniplace.global.storage.StorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "ai.internal.token=synthetic-document-token", "storage.type=local",
        "spring.mail.username=acceptance@example.invalid", "spring.mail.password=synthetic-mail-password",
        "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/uniplace-document-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class AiDownloadAccessMySqlTest {
    private static final String OWNER = "document-test-owner";
    private static final String OTHER = "document-test-other";
    private static final String ADMIN = "document-test-admin";
    private static final String TOKEN = "synthetic-document-token";
    private static final String MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final byte[] WORKBOOK = "synthetic workbook contents".getBytes(StandardCharsets.UTF_8);
    private static final String LEGACY_ORDER = "purchase_order_legacy.xlsx";
    private static final String EXPIRED_ORDER = "purchase_order_expired.xlsx";
    private static final String ORDER_ROUTE = "/ai/payment/order-form/download/" + LEGACY_ORDER;
    private static final String ORDER_STATUS = "/ai/payment/order-form/requests/";
    private static final String REQUEST_ID = "a".repeat(32);
    private static final String RETRY_NOTIFICATION = "/notification/retry";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final HttpServer AI = createAiStub();

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtProvider jwt;
    @Autowired private StorageService storage;
    @Autowired private AiDocumentAccess aiDocuments;
    @Autowired private EntityManager entityManager;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("ai.fastapi.base-url", () -> "http://127.0.0.1:" + AI.getAddress().getPort());
    }

    @AfterAll
    static void stopAiStub() {
        AI.stop(0);
    }

    @BeforeEach
    void createAccounts() {
        addAccount(OWNER, "tenant", "01099990001");
        addAccount(OTHER, "tenant", "01099990002");
        addAccount(ADMIN, "admin", "01099990003");
    }

    @Test
    void stockAlertsRequireAnAdminTokenAndAnActiveAdminAccount() throws Exception {
        String route = "/ai/admin/stock-alerts";
        String admin = bearer(ADMIN, "admin");
        mvc.perform(get(route)).andExpect(status().isUnauthorized());
        for (String token : new String[]{bearer("guest", "guest"), bearer(OWNER, "tenant"), bearer(ADMIN, "tenant")}) {
            mvc.perform(get(route).header("Authorization", token)).andExpect(status().isForbidden());
        }
        mvc.perform(get(route).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.alert").value("low stock"));
        jdbc.update("UPDATE users SET user_role='tenant' WHERE user_id=?", ADMIN);
        entityManager.clear();
        mvc.perform(get(route).header("Authorization", admin))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data.alert").doesNotExist());
        mvc.perform(post("/ai/chat/admin-chatbot").header("Authorization", admin)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void paymentSummaryKeepsTheExistingLinkForOnlyItsOwner() throws Exception {
        String filename = "payment_summary_test.xlsx";
        String uploadPath = "/v1/ai/files/upload";
        var file = new MockMultipartFile("files", filename, MIME, WORKBOOK);
        mvc.perform(multipart("/files").file(file).param("fileParentType", "AI_DOCUMENT").param("fileParentId", "0"))
                .andExpect(status().isForbidden());
        mvc.perform(multipart(uploadPath).file(file).param("fileParentType", "AI_DOCUMENT").param("fileParentId", "0"))
                .andExpect(status().isUnauthorized());
        var uploaded = mvc.perform(multipart(uploadPath).file(file)
                        .header("X-Internal-Token", TOKEN).param("fileParentType", "AI_DOCUMENT")
                        .param("fileParentId", "0").param("documentOwnerId", OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files[0].filePath").doesNotExist())
                .andReturn();
        var meta = json.readTree(uploaded.getResponse().getContentAsString()).at("/data/files/0");
        String downloadUrl = meta.get("downloadUrl").asText();
        String fileId = meta.get("fileId").asText();
        assertThat(downloadUrl).isEqualTo("/files/" + fileId + "/download");
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM private_ai_document_files WHERE file_id = ?",
                String.class, fileId)).isEqualTo(OWNER);

        mvc.perform(get(downloadUrl)).andExpect(status().isUnauthorized());
        for (String principal : new String[]{bearer(OTHER, "tenant"), bearer(ADMIN, "admin"), bearer("guest", "guest")}) {
            mvc.perform(get(downloadUrl).header("Authorization", principal)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/files/admin/" + fileId + "/view").header("Authorization", bearer(ADMIN, "admin")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/files/" + fileId).header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.filePath").doesNotExist());
        mvc.perform(get(downloadUrl).header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isOk()).andExpect(content().bytes(WORKBOOK))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void previousOrderLinksRequireTheCurrentAdministratorRole() throws Exception {
        String adminToken = bearer(ADMIN, "admin");
        String oldOrderPath = "AI_DOCUMENT/order-acceptance";
        String storedName = "synthetic-legacy-order.xlsx";
        storage.store(new MockMultipartFile("files", LEGACY_ORDER, MIME, WORKBOOK), oldOrderPath, storedName);
        try {
            int orderId = legacyFile(LEGACY_ORDER, oldOrderPath, storedName);
            int unownedSummary = legacyFile("payment_summary_unowned.xlsx", oldOrderPath, "unowned-summary.xlsx");
            String storedDownload = "/files/" + orderId + "/download";
            var uploadedOrder = mvc.perform(multipart("/v1/ai/files/upload")
                            .file(new MockMultipartFile("files", LEGACY_ORDER, MIME, WORKBOOK))
                            .header("X-Internal-Token", TOKEN).param("fileParentType", "AI_DOCUMENT")
                            .param("fileParentId", "0"))
                    .andExpect(status().isOk()).andReturn();
            String privateOrderDownload = json.readTree(uploadedOrder.getResponse().getContentAsString())
                    .at("/data/files/0/downloadUrl").asText();
            mvc.perform(get(privateOrderDownload).header("Authorization", bearer(OTHER, "tenant")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(privateOrderDownload).header("Authorization", adminToken))
                    .andExpect(status().isOk()).andExpect(content().bytes(WORKBOOK));
            mvc.perform(get(storedDownload).header("Authorization", adminToken))
                    .andExpect(status().isOk()).andExpect(content().bytes(WORKBOOK));
            mvc.perform(get("/files/" + unownedSummary + "/download").header("Authorization", adminToken))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/static-files/" + oldOrderPath + "/" + storedName).header("Authorization", adminToken))
                    .andExpect(status().isForbidden());
            mvc.perform(get(ORDER_ROUTE)).andExpect(status().isUnauthorized());
            mvc.perform(get(ORDER_ROUTE).header("Authorization", bearer(OTHER, "tenant")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(ORDER_ROUTE).header("Authorization", bearer("guest", "guest")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(ORDER_ROUTE).header("Authorization", adminToken))
                    .andExpect(status().isOk()).andExpect(content().bytes(WORKBOOK));
            mvc.perform(get(ORDER_ROUTE.replace(LEGACY_ORDER, EXPIRED_ORDER)).header("Authorization", adminToken))
                    .andExpect(status().isGone())
                    .andExpect(jsonPath("$.errorCode").value("FILE_AI_410"))
                    .andExpect(header().string("Cache-Control", "no-store"));

            jdbc.update("UPDATE users SET user_role = 'tenant' WHERE user_id = ?", ADMIN);
            entityManager.clear();
            mvc.perform(get(ORDER_ROUTE).header("Authorization", adminToken)).andExpect(status().isForbidden());
            mvc.perform(get(storedDownload).header("Authorization", adminToken)).andExpect(status().isForbidden());
            mvc.perform(get(privateOrderDownload).header("Authorization", adminToken)).andExpect(status().isForbidden());
        } finally {
            storage.delete(oldOrderPath, storedName);
        }
    }

    @Test
    void onlyTheCurrentAdministratorCanCheckTheirOrderRequest() throws Exception {
        String link = ORDER_STATUS + REQUEST_ID;
        String retryLink = link + RETRY_NOTIFICATION;
        String adminToken = bearer(ADMIN, "admin");
        mvc.perform(get(link)).andExpect(status().isUnauthorized());
        mvc.perform(post(retryLink)).andExpect(status().isUnauthorized());
        mvc.perform(get(link).header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isForbidden());
        mvc.perform(get(link).header("Authorization", bearer("guest", "guest")))
                .andExpect(status().isForbidden());
        mvc.perform(post(retryLink).header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isForbidden());
        mvc.perform(post(retryLink).header("Authorization", bearer("guest", "guest")))
                .andExpect(status().isForbidden());
        mvc.perform(get(ORDER_STATUS + "invalid").header("Authorization", adminToken))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ORDER_STATUS + "invalid" + RETRY_NOTIFICATION).header("Authorization", adminToken))
                .andExpect(status().isBadRequest());
        mvc.perform(get(link).header("Authorization", adminToken)
                        .header("X-Order-Owner", "ignored-client-owner"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("ready"))
                .andExpect(jsonPath("$.data.metadata.file_name").value(LEGACY_ORDER))
                .andExpect(jsonPath("$.data.metadata.event_status.status").value("unconfirmed"))
                .andExpect(jsonPath("$.data.metadata.event_status.retryable").value(true));
        mvc.perform(post(retryLink).header("Authorization", adminToken)
                        .header("X-Order-Owner", "ignored-client-owner"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("ready"))
                .andExpect(jsonPath("$.data.metadata.file_name").value(LEGACY_ORDER))
                .andExpect(jsonPath("$.data.metadata.event_status.status").value("sent"));

        jdbc.update("UPDATE users SET user_role = 'tenant' WHERE user_id = ?", ADMIN);
        entityManager.clear();
        mvc.perform(get(link).header("Authorization", adminToken)).andExpect(status().isForbidden());
        mvc.perform(post(retryLink).header("Authorization", adminToken)).andExpect(status().isForbidden());
    }

    @Test
    void onlyTheCurrentAdministratorCanReadAndChangeAnExactTour() throws Exception {
        String base = "/admin/tour-reservations";
        String detail = base + "/1";
        String adminToken = bearer(ADMIN, "admin");
        mvc.perform(get(detail)).andExpect(status().isUnauthorized());
        mvc.perform(get(detail).header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isForbidden());
        mvc.perform(get(detail).header("Authorization", adminToken)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.tourId").value(1))
                .andExpect(jsonPath("$.data.tourPwd").doesNotExist());
        mvc.perform(get(base + "/2147483647").header("Authorization", adminToken))
                .andExpect(status().isNotFound());

        jdbc.update("UPDATE users SET user_role = 'tenant' WHERE user_id = ?", ADMIN);
        entityManager.clear();
        mvc.perform(get(base).header("Authorization", adminToken)).andExpect(status().isForbidden());
        mvc.perform(get(detail).header("Authorization", adminToken)).andExpect(status().isForbidden());
        mvc.perform(put(base + "/status/1").param("status", "cancelled").header("Authorization", adminToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void expirationKeepsOwnershipAndRemovesOnlyExpiredBytes() throws Exception {
        int expired = uploadSummary("payment_summary_expired.xlsx");
        int active = uploadSummary("payment_summary_active.xlsx");
        int existing = uploadSummary("payment_summary_existing.xlsx");
        jdbc.update("UPDATE private_ai_document_files SET expires_at = UTC_TIMESTAMP(6) WHERE file_id = ?", expired);
        jdbc.update("UPDATE private_ai_document_files SET expires_at = NULL WHERE file_id = ?", existing);
        String link = "/files/" + expired + "/download";
        String ownerToken = bearer(OWNER, "tenant");
        mvc.perform(get(link).header("Authorization", bearer(OTHER, "tenant"))).andExpect(status().isForbidden());
        mvc.perform(get(link).header("Authorization", ownerToken))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.errorCode").value("FILE_AI_410"))
                .andExpect(header().string("Cache-Control", "no-store"));
        assertThat(jdbc.queryForObject("SELECT content FROM private_ai_document_files WHERE file_id = ?",
                byte[].class, expired)).isEqualTo(WORKBOOK);

        aiDocuments.purgeExpiredContent();
        aiDocuments.purgeExpiredContent();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM private_ai_document_files
                WHERE file_id = ? AND owner_user_id = ? AND content IS NULL AND purged_at IS NOT NULL
                """, Integer.class, expired, OWNER)).isOne();
        mvc.perform(get(link).header("Authorization", ownerToken)).andExpect(status().isGone());
        for (int available : new int[]{active, existing}) {
            mvc.perform(get("/files/" + available + "/download").header("Authorization", ownerToken))
                    .andExpect(status().isOk()).andExpect(content().bytes(WORKBOOK));
        }
    }

    private int uploadSummary(String filename) throws Exception {
        var result = mvc.perform(multipart("/v1/ai/files/upload")
                .file(new MockMultipartFile("files", filename, MIME, WORKBOOK))
                .header("X-Internal-Token", TOKEN).param("fileParentType", "AI_DOCUMENT")
                .param("fileParentId", "0").param("documentOwnerId", OWNER))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).at("/data/files/0/fileId").asInt();
    }

    private void addAccount(String id, String role, String telephone) {
        jdbc.update("""
                INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
                VALUES (?, ?, ?, 'fixture-password', '1990-01-01', ?, ?)
                """, id, id, id + "@example.invalid", telephone, role);
    }

    private int legacyFile(String filename, String path, String storedName) {
        jdbc.update("""
                INSERT INTO files (file_parent_type, file_parent_id, file_path, origin_filename,
                    rename_filename, file_size, file_type, delete_yn)
                VALUES ('AI_DOCUMENT', 0, ?, ?, ?, ?, '.xlsx', 'N')
                """, path, filename, storedName, WORKBOOK.length);
        return jdbc.queryForObject("SELECT file_id FROM files WHERE rename_filename = ?", Integer.class, storedName);
    }

    private String bearer(String user, String role) {
        return "Bearer " + jwt.createAccessToken(user, role);
    }

    private static HttpServer createAiStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/ai/admin/stock-alerts", exchange -> {
                try (exchange) {
                    if (!TOKEN.equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    byte[] body = "{\"alert\":\"low stock\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/ai/payments/order-forms/downloads/", exchange -> {
                try (exchange) {
                    if (!TOKEN.equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    if (exchange.getRequestURI().getPath().endsWith("/" + EXPIRED_ORDER)) {
                        exchange.sendResponseHeaders(410, -1);
                        return;
                    }
                    exchange.sendResponseHeaders(200, WORKBOOK.length);
                    exchange.getResponseBody().write(WORKBOOK);
                }
            });
            String statusPath = "/api/v1/ai/payments/order-forms/requests/" + REQUEST_ID;
            server.createContext(statusPath, exchange -> {
                try (exchange) {
                    String owner = Base64.getUrlEncoder().encodeToString(ADMIN.getBytes(StandardCharsets.UTF_8));
                    if (!TOKEN.equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))
                            || !owner.equals(exchange.getRequestHeaders().getFirst("X-Order-Owner"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    String path = exchange.getRequestURI().getPath();
                    String method = exchange.getRequestMethod();
                    boolean retry = (statusPath + RETRY_NOTIFICATION).equals(path) && "POST".equals(method);
                    if (!retry && !(statusPath.equals(path) && "GET".equals(method))) {
                        exchange.sendResponseHeaders(404, -1);
                        return;
                    }
                    byte[] answer = """
                            {"status":"ready","answer":"발주서 생성 완료","metadata":{
                                "file_name":"%s","event_status":{"status":"%s","retryable":%s}
                            }}
                            """.formatted(LEGACY_ORDER, retry ? "sent" : "unconfirmed", !retry)
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, answer.length);
                    exchange.getResponseBody().write(answer);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot start the loopback AI fixture", exception);
        }
    }
}
