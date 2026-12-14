package org.myweb.uniplace.domain.inspection.domain.application;

import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.domain.entity.UploadFile;
import org.myweb.uniplace.domain.inspection.api.dto.request.InspectionCreateRequest;
import org.myweb.uniplace.domain.inspection.domain.repository.InspectionRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.JwtProvider;
import org.myweb.uniplace.global.storage.StorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "inspection.analysis.dispatch-enabled=false",
        "storage.type=local", "spring.mail.username=acceptance@example.invalid",
        "spring.mail.password=synthetic-mail-password", "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/inspection-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class InspectionRecoveryMySqlTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @TempDir
    static Path uploads;

    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<String> LAST_BODY = new AtomicReference<>();
    private static final AtomicReference<Reply> REPLY = new AtomicReference<>();
    private static final AtomicReference<PausedReply> PAUSE = new AtomicReference<>();
    private static final HttpServer AI = startAiStub();

    @Autowired InspectionService inspections;
    @Autowired InspectionRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired EntityManager entityManager;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("file.upload-path", uploads::toString);
        registry.add("ai.fastapi.base-url", () -> "http://127.0.0.1:" + AI.getAddress().getPort());
    }

    @AfterAll
    static void stopAiStub() {
        AI.stop(0);
    }

    @Test
    void storesFailedAnalysisSeparatelyAndSerializesRetryAgainstTheOriginalPhotos() throws Exception {
        String admin = jdbc.queryForObject("SELECT user_id FROM users WHERE user_role = 'admin' LIMIT 1", String.class);
        Integer room = jdbc.queryForObject("SELECT room_id FROM rooms ORDER BY room_id LIMIT 1", Integer.class);
        var request = new InspectionCreateRequest();
        request.setSpaceType("room");
        request.setSpaceId(room);
        request.setInspectionMemo("합성 점검");
        var original = photo(Color.WHITE);
        var changed = photo(Color.BLACK);

        int records = countInspections();
        int files = countPhotos();
        REPLY.set(new Reply(400, """
                {"detail":{"code":"INSPECTION_AFTER_INVALID","message":"사진 오류"}}
                """));
        assertThatThrownBy(() -> inspections.createInspection(request, original, admin))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_INVALID_IMAGE));
        assertThat(countInspections()).isEqualTo(records);
        assertThat(countPhotos()).isEqualTo(files);

        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        var baseline = inspections.createInspection(request, original, admin);
        assertThat(baseline.getInspectionStatus()).isEqualTo("completed");
        assertThat(baseline.getBeforeFileId()).isNull();

        REPLY.set(new Reply(503, """
                {"detail":{"code":"INSPECTION_ANALYSIS_UNAVAILABLE","message":"재시도 가능"}}
                """));
        var failed = inspections.createInspection(request, changed, admin);
        assertThat(failed.getInspectionStatus()).isEqualTo("analysis_failed");
        assertThat(failed.getBeforeFileId()).isEqualTo(baseline.getAfterFileId());
        assertThat(failed.getChangePercent()).isNull();
        assertThat(failed.getTickets()).isEmpty();

        assertThatThrownBy(() -> inspections.retryAnalysis(failed.getInspectionId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE));
        REPLY.set(Reply.success(25, false, true, "[]", "Gemini API 키가 설정되지 않아 분석을 생략했습니다."));
        assertThatThrownBy(() -> inspections.retryAnalysis(failed.getInspectionId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE));
        assertThat(inspections.getInspection(failed.getInspectionId()).getInspectionStatus()).isEqualTo("analysis_failed");

        REPLY.set(Reply.success(0, false, false, "[]", "변화 없음"));
        var unchanged = inspections.createInspection(request, original, admin);
        assertThat(unchanged.getInspectionStatus()).isEqualTo("no_change");
        assertThat(unchanged.getBeforeFileId()).isEqualTo(baseline.getAfterFileId());

        int beforeRetries = CALLS.get();
        REPLY.set(Reply.success(25, false, true, """
                [{"issue_type":"wall_crack","severity":"medium","description":"합성 균열"}]
                """, "벽에 균열이 있습니다."));
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return inspections.retryAnalysis(failed.getInspectionId());
            });
            var second = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return inspections.retryAnalysis(failed.getInspectionId());
            });
            for (var result : List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS))) {
                assertThat(result.getInspectionId()).isEqualTo(failed.getInspectionId());
                assertThat(result.getAfterFileId()).isEqualTo(failed.getAfterFileId());
                assertThat(result.getInspectionStatus()).isEqualTo("issue_detected");
                assertThat(result.getTickets()).hasSize(1);
            }
        }
        assertThat(CALLS.get()).isEqualTo(beforeRetries + 1);
        var sent = json.readTree(LAST_BODY.get());
        assertThat(sent.path("before_image_b64").asText()).isEqualTo(Base64.getEncoder().encodeToString(original.getBytes()));
        assertThat(sent.path("after_image_b64").asText()).isEqualTo(Base64.getEncoder().encodeToString(changed.getBytes()));
        var reloaded = inspections.getInspection(failed.getInspectionId());
        assertThat(reloaded.getAiSummary()).isEqualTo("벽에 균열이 있습니다.");
        assertThat(reloaded.getTickets()).hasSize(1);

        mvc.perform(post("/admin/inspections/{id}/retry", failed.getInspectionId()).with(user("fixture").roles("TENANT")))
                .andExpect(status().isForbidden());
    }

    @Test
    void inspectionMetadataKeepsStorageOriginUrlsPrivate() {
        var storage = mock(StorageService.class);
        var file = UploadFile.builder().fileId(41).fileParentType("INSPECTION").fileParentId(0)
                .filePath("INSPECTION/fixture").renameFilename("stored.png").build();
        var metadata = FileResponse.fromEntity(file, storage);
        assertThat(metadata.getViewUrl()).isEqualTo("/files/41/view");
        assertThat(metadata.getAdminDownloadUrl()).isEqualTo("/files/admin/41/download");
        verifyNoInteractions(storage);
    }

    @Test
    @Transactional
    void previousCurrentAndComparisonPhotosUseTheSameAuthenticatedLinks() throws Exception {
        String adminId = jdbc.queryForObject(
                "SELECT user_id FROM users WHERE user_role = 'admin' AND user_st = 'active' AND delete_yn = 'N' LIMIT 1",
                String.class);
        String admin = "Bearer " + jwt.createAccessToken(adminId, "admin");
        var request = new InspectionCreateRequest();
        request.setSpaceType("building");
        request.setSpaceId(1);
        var original = photo(Color.WHITE);
        var changed = photo(Color.BLACK);
        var comparison = photo(Color.RED);
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        inspections.createInspection(request, original, adminId);
        REPLY.set(new Reply(200, """
                {"change_percent":15,"is_first_inspection":false,"has_significant_change":true,
                 "diff_image_b64":"%s","detected_issues":[],"ai_summary":"차이 감지"}
                """.formatted(Base64.getEncoder().encodeToString(comparison.getBytes()))));
        var result = inspections.createInspection(request, changed, adminId);
        var links = List.of(result.getBeforeFileViewUrl(), result.getAfterFileViewUrl(), result.getDiffFileViewUrl());
        var photos = List.of(original, changed, comparison);
        for (int i = 0; i < links.size(); i++) {
            String link = links.get(i);
            assertThat(link).matches("/files/[0-9]+/view");
            mvc.perform(get(link)).andExpect(status().isUnauthorized());
            mvc.perform(get(link).header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(content().bytes(photos.get(i).getBytes()))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    @Test
    @Transactional
    void inspectionPhotosAndAnalysisRequireTheCurrentAdministratorRole() throws Exception {
        jdbc.update("""
                INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
                VALUES ('photo-admin', 'Admin', 'photo-admin@example.invalid', 'fixture', '2000-01-01', '01099990051', 'admin'),
                       ('photo-tenant', 'Tenant', 'photo-tenant@example.invalid', 'fixture', '2000-01-01', '01099990052', 'tenant')
                """);
        String admin = "Bearer " + jwt.createAccessToken("photo-admin", "admin");
        String tenant = "Bearer " + jwt.createAccessToken("photo-tenant", "tenant");
        String guest = "Bearer " + jwt.createAccessToken("guest", "guest");
        var image = photo(Color.GREEN);
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        var created = mvc.perform(multipart("/admin/inspections").file(image)
                        .param("spaceType", "building").param("spaceId", "1").header("Authorization", admin))
                .andExpect(status().isOk()).andReturn();
        var data = json.readTree(created.getResponse().getContentAsString()).get("data");
        int fileId = data.get("afterFileId").asInt();
        String detail = "/admin/inspections/" + data.get("inspectionId").asInt();
        String photoPath = "/files/" + fileId;
        String list = "?fileParentType=INSPECTION&fileParentId=0";
        assertThat(data.get("afterFileViewUrl").asText()).isEqualTo(photoPath + "/view");
        entityManager.flush();
        String storedPath = jdbc.queryForObject(
                "SELECT CONCAT('/static-files/', file_path, '/', rename_filename) FROM files WHERE file_id = ?",
                String.class, fileId);
        mvc.perform(get(storedPath).header("Authorization", admin)).andExpect(status().isForbidden());
        for (String base : List.of("/files", "/files/admin")) {
            String metadata = base + "/" + fileId;
            for (String path : List.of(base + list, metadata, metadata + "/view", metadata + "/download")) {
                mvc.perform(get(path)).andExpect(status().isUnauthorized());
                mvc.perform(get(path).header("Authorization", tenant)).andExpect(status().isForbidden());
                mvc.perform(get(path).header("Authorization", guest)).andExpect(status().isForbidden());
            }
            mvc.perform(get(base + list).header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").isNotEmpty())
                    .andExpect(jsonPath("$.data[*].filePath").value(everyItem(nullValue())))
                    .andExpect(jsonPath("$.data[*].renameFilename").value(everyItem(nullValue())));
            mvc.perform(get(metadata).header("Authorization", admin)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.filePath").doesNotExist())
                    .andExpect(jsonPath("$.data.renameFilename").doesNotExist())
                    .andExpect(jsonPath("$.data.viewUrl").value(photoPath + "/view"));
            for (String path : List.of(metadata + "/view", metadata + "/download")) {
                mvc.perform(get(path).header("Authorization", admin))
                        .andExpect(status().isOk()).andExpect(content().bytes(image.getBytes()))
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andExpect(header().string("X-Content-Type-Options", "nosniff"));
            }
        }
        mvc.perform(multipart("/files").file(new MockMultipartFile("files", "extra.png", "image/png", image.getBytes()))
                        .param("fileParentType", "inspection").param("fileParentId", "0"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/files" + list).contentType("application/json").content("[" + fileId + "]"))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/files" + list).header("Authorization", tenant)
                        .contentType("application/json").content("[" + fileId + "]"))
                .andExpect(status().isForbidden());
        mvc.perform(get(detail).header("Authorization", admin)).andExpect(status().isOk());
        jdbc.update("UPDATE users SET user_role = 'tenant' WHERE user_id = 'photo-admin'");
        entityManager.clear();
        for (String path : List.of(detail, "/files" + list, photoPath, photoPath + "/view",
                photoPath + "/download", "/files/admin/" + fileId + "/view")) {
            mvc.perform(get(path).header("Authorization", admin)).andExpect(status().isForbidden());
        }
        mvc.perform(post(detail + "/retry").header("Authorization", admin)).andExpect(status().isForbidden());
        mvc.perform(delete(detail).header("Authorization", admin)).andExpect(status().isForbidden());
        mvc.perform(delete("/files/admin").header("Authorization", admin)
                        .contentType("application/json").content("[" + fileId + "]"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET user_role = 'admin' WHERE user_id = 'photo-admin'");
        entityManager.clear();
        mvc.perform(get(photoPath + "/view").header("Authorization", admin)).andExpect(content().bytes(image.getBytes()));
        mvc.perform(delete(detail).header("Authorization", admin)).andExpect(status().isOk());
        mvc.perform(get("/files/admin/" + fileId + "/view").header("Authorization", admin))
                .andExpect(status().isNotFound());
    }

    private int countInspections() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM inspection", Integer.class);
    }

    private int countPhotos() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM files WHERE file_parent_type = 'INSPECTION'", Integer.class);
    }

    private String activeAdmin() {
        return jdbc.queryForObject("""
                SELECT user_id FROM users WHERE user_role = 'admin' AND user_st = 'active'
                    AND delete_yn = 'N' ORDER BY user_id LIMIT 1
                """, String.class);
    }

    private InspectionCreateRequest request(int space, String id) {
        var request = new InspectionCreateRequest();
        request.setSpaceType("building");
        request.setSpaceId(space);
        request.setRequestId(id);
        return request;
    }

    @Test
    void simultaneousUploadsShareOneRecordAndDeletedRequestsStayDeleted() throws Exception {
        String admin = activeAdmin();
        var request = request(302, "a".repeat(32));
        var original = photo(Color.ORANGE);
        int records = countInspections();
        int files = countPhotos();
        int calls = CALLS.get();
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var uploads = executor.invokeAll(java.util.Collections.nCopies(2, () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return inspections.queueInspection(request, original, admin).getInspectionId();
            }));
            var saved = inspections.getByRequestId(admin, request.getRequestId());
            for (var upload : uploads) {
                assertThat(upload.get()).isEqualTo(saved.getInspectionId());
            }
            assertThat(countInspections()).isEqualTo(records + 1);
            assertThat(countPhotos()).isEqualTo(files + 1);
            assertThat(saved.getInspectionStatus()).isEqualTo("analysis_pending");
            assertThat(saved.getAnalysisId()).matches("[0-9a-f]{32}");
            assertThat(inspections.cancelAnalysis(saved.getInspectionId(), saved.getAnalysisId()).getInspectionStatus())
                    .isEqualTo("analysis_cancelled");
            assertThat(inspections.processNextAnalysis()).isFalse();
            assertThat(CALLS.get()).isEqualTo(calls);
            inspections.deleteInspection(saved.getInspectionId());
            assertThatThrownBy(() -> inspections.queueInspection(request, original, admin))
                    .isInstanceOfSatisfying(BusinessException.class,
                            failure -> assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSPECTION_NOT_FOUND));
            assertThat(countInspections()).isEqualTo(records);
        }
    }

    @Test
    @Transactional
    void recoversLossByCreatorAndRejectsDifferentUploadsAndRevokedAdministrators() throws Exception {
        jdbc.update("""
                INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
                VALUES ('queue-admin', 'Admin', 'queue-admin@example.invalid', 'fixture', '2000-01-01', '01099990055', 'admin')
                """);
        String owner = "Bearer " + jwt.createAccessToken("queue-admin", "admin");
        String other = "Bearer " + jwt.createAccessToken(activeAdmin(), "admin");
        String key = "b".repeat(32);
        String root = "/admin/inspections";
        String lookup = root + "/requests/" + key;
        mvc.perform(multipart(root).file(photo(Color.WHITE)).param("async", "true")
                        .param("spaceType", "building").param("spaceId", "303").header("Authorization", owner))
                .andExpect(status().isBadRequest());
        var created = mvc.perform(multipart(root).file(photo(Color.WHITE)).param("async", "true")
                        .param("spaceType", "building").param("spaceId", "303").param("requestId", key)
                        .header("Authorization", owner))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.inspectionStatus").value("analysis_pending")).andReturn();
        var data = json.readTree(created.getResponse().getContentAsString()).path("data");
        int id = data.path("inspectionId").asInt();
        String attempt = data.path("analysisId").asText();
        String cancel = root + "/" + id + "/analysis/" + attempt + "/cancel";
        mvc.perform(get(lookup).header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.inspectionId").value(id));
        mvc.perform(get(lookup).header("Authorization", other)).andExpect(status().isNotFound());
        mvc.perform(get(lookup)).andExpect(status().isUnauthorized());
        mvc.perform(multipart(root).file(photo(Color.RED)).param("async", "true")
                        .param("spaceType", "building").param("spaceId", "303").param("requestId", key)
                        .header("Authorization", owner)).andExpect(status().isConflict());
        mvc.perform(multipart(root).file(photo(Color.WHITE)).param("async", "true")
                        .param("spaceType", "building").param("spaceId", "303").param("requestId", key)
                        .param("inspectionMemo", "다른 점검").header("Authorization", owner)).andExpect(status().isConflict());
        mvc.perform(post(cancel).header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inspectionStatus").value("analysis_cancelled"));
        String retry = root + "/" + id + "/retry?async=true&analysisId=" + attempt;
        mvc.perform(post(retry).header("Authorization", owner)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.inspectionStatus").value("analysis_pending"));
        jdbc.update("UPDATE users SET user_role = 'tenant' WHERE user_id = 'queue-admin'");
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get(lookup).header("Authorization", owner)).andExpect(status().isForbidden());
        mvc.perform(post(cancel).header("Authorization", owner)).andExpect(status().isForbidden());
        mvc.perform(post(retry).header("Authorization", owner)).andExpect(status().isForbidden());
    }

    private record PausedReply(CountDownLatch started, CountDownLatch resume) {
        static PausedReply next() {
            var pause = new PausedReply(new CountDownLatch(1), new CountDownLatch(1));
            PAUSE.set(pause);
            return pause;
        }
    }

    @Test
    void lateResultCannotReplaceRetryCreateTicketsOrUploadAnotherComparison() throws Exception {
        String admin = activeAdmin();
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        var baseline = inspections.createInspection(request(304, null), photo(Color.WHITE), admin);
        var pending = inspections.queueInspection(request(304, "c".repeat(32)), photo(Color.BLACK), admin);
        int id = pending.getInspectionId();
        int files = countPhotos();
        REPLY.set(new Reply(200, """
                {"change_percent":34,"is_first_inspection":false,"has_significant_change":true,
                 "diff_image_b64":"%s","detected_issues":[{"issue_type":"late","severity":"low"}],"ai_summary":"old"}
                """.formatted(Base64.getEncoder().encodeToString(photo(Color.RED).getBytes()))));
        var pause = PausedReply.next();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var old = executor.submit(inspections::processNextAnalysis);
            try {
                assertThat(pause.started().await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(inspections.getInspection(id).getInspectionStatus()).isEqualTo("analysis_running");
                assertThat(inspections.processNextAnalysis()).isFalse();
                assertThat(inspections.cancelAnalysis(id, pending.getAnalysisId()).getInspectionStatus())
                        .isEqualTo("analysis_cancelled");
                var retry = inspections.queueRetry(id, pending.getAnalysisId());
                assertThat(retry.getAnalysisId()).isNotEqualTo(pending.getAnalysisId());
                assertThat(retry.getBeforeFileId()).isEqualTo(baseline.getAfterFileId());
                assertThat(retry.getAfterFileId()).isEqualTo(pending.getAfterFileId());
                assertThat(inspections.cancelAnalysis(id, pending.getAnalysisId()).getInspectionStatus())
                        .isEqualTo("analysis_pending");
                REPLY.set(Reply.success(37, false, true, """
                        [{"issue_type":"new","severity":"medium","description":"새 티켓"}]
                        """, "new"));
                assertThat(inspections.processNextAnalysis()).isTrue();
                assertThat(inspections.getInspection(id).getInspectionStatus()).isEqualTo("issue_detected");
            } finally {
                pause.resume().countDown();
            }
            assertThat(old.get(5, TimeUnit.SECONDS)).isTrue();
        }
        var result = inspections.getByRequestId(admin, "c".repeat(32));
        assertThat(result.getAiSummary()).isEqualTo("new");
        assertThat(result.getTickets()).hasSize(1);
        assertThat(result.getDiffFileId()).isNull();
        assertThat(countPhotos()).isEqualTo(files);
    }

    @Test
    void backToBackInspectionsWaitForTheirOwnSpaceAndUseThePredecessorsPhoto() throws Exception {
        String admin = activeAdmin();
        var white = photo(Color.WHITE);
        var black = photo(Color.BLACK);
        var first = inspections.queueInspection(request(307, "1".repeat(32)), white, admin);
        var second = inspections.queueInspection(request(307, "2".repeat(32)), black, admin);
        var independent = inspections.queueInspection(request(308, "3".repeat(32)), black, admin);
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        var pause = PausedReply.next();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var worker = executor.submit(inspections::processNextAnalysis);
            try {
                assertThat(pause.started().await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(inspections.getInspection(first.getInspectionId()).getInspectionStatus())
                        .isEqualTo("analysis_running");
                assertThat(inspections.processNextAnalysis()).isTrue();
                assertThat(inspections.getInspection(independent.getInspectionId()).getInspectionStatus())
                        .isEqualTo("completed");
                assertThat(inspections.getInspection(second.getInspectionId()).getInspectionStatus())
                        .isEqualTo("analysis_pending");
                assertThat(inspections.processNextAnalysis()).isFalse();
            } finally {
                pause.resume().countDown();
            }
            assertThat(worker.get(5, TimeUnit.SECONDS)).isTrue();
        }
        REPLY.set(Reply.success(65, false, true, """
                [{"issue_type":"wall_crack","severity":"high","description":"합성 균열"}]
                """, "변화 감지"));
        assertThat(inspections.processNextAnalysis()).isTrue();
        var result = inspections.getInspection(second.getInspectionId());
        assertThat(result.getBeforeFileId()).isEqualTo(first.getAfterFileId());
        assertThat(result.getAfterFileId()).isEqualTo(second.getAfterFileId());
        assertThat(result.getInspectionStatus()).isEqualTo("issue_detected");
        assertThat(result.getTickets()).hasSize(1);
        var sent = json.readTree(LAST_BODY.get());
        assertThat(sent.path("before_image_b64").asText()).isEqualTo(Base64.getEncoder().encodeToString(white.getBytes()));
        assertThat(sent.path("after_image_b64").asText()).isEqualTo(Base64.getEncoder().encodeToString(black.getBytes()));
    }

    @Test
    void retryKeepsTheOriginalPairEvenIfAnOlderFailedInspectionHasSinceCompleted() throws Exception {
        String admin = activeAdmin();
        var first = inspections.queueInspection(request(309, "4".repeat(32)), photo(Color.RED), admin);
        var second = inspections.queueInspection(request(309, "5".repeat(32)), photo(Color.BLUE), admin);
        REPLY.set(new Reply(503, "{}"));
        assertThat(inspections.processNextAnalysis()).isTrue();
        assertThat(inspections.processNextAnalysis()).isTrue();
        assertThat(inspections.getInspection(second.getInspectionId()).getBeforeFileId()).isNull();
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        for (var item : List.of(first, second)) {
            inspections.queueRetry(item.getInspectionId(), item.getAnalysisId());
            assertThat(inspections.processNextAnalysis()).isTrue();
            var saved = inspections.getInspection(item.getInspectionId());
            assertThat(saved.getInspectionStatus()).isEqualTo("completed");
            assertThat(saved.getBeforeFileId()).isNull();
            assertThat(saved.getAfterFileId()).isEqualTo(item.getAfterFileId());
        }
    }

    @Test
    void cancellationReleasesWorkerWithoutWaitingForTheModelResponse() throws Exception {
        var queued = inspections.queueInspection(request(306, "9".repeat(32)), photo(Color.BLUE), activeAdmin());
        REPLY.set(Reply.success(0, true, false, "[]", "late"));
        var pause = PausedReply.next();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var worker = executor.submit(inspections::processNextAnalysis);
            try {
                assertThat(pause.started().await(5, TimeUnit.SECONDS)).isTrue();
                inspections.cancelAnalysis(queued.getInspectionId(), queued.getAnalysisId());
                assertThat(worker.get(5, TimeUnit.SECONDS)).isTrue();
                var saved = inspections.getInspection(queued.getInspectionId());
                assertThat(saved.getInspectionStatus()).isEqualTo("analysis_cancelled");
                assertThat(saved.getAiSummary()).isNull();
                assertThat(saved.getTickets()).isEmpty();
            } finally {
                pause.resume().countDown();
            }
        }
    }

    @Test
    void interruptedAndFailedAttemptsRequireExplicitRetryAndNeverBecomeBaselines() throws Exception {
        String admin = activeAdmin();
        var pending = inspections.queueInspection(request(305, "d".repeat(32)), photo(Color.RED), admin);
        int id = pending.getInspectionId();
        jdbc.update("""
                UPDATE inspection SET inspection_st='analysis_running', analysis_started_at=UTC_TIMESTAMP(6)
                WHERE inspection_id=?
                """, id);
        assertThat(repository.expireInterruptedAnalyses("expired")).isZero();
        jdbc.update("UPDATE inspection SET analysis_started_at=UTC_TIMESTAMP(6) - INTERVAL 2 MINUTE WHERE inspection_id=?", id);
        assertThat(repository.expireInterruptedAnalyses("expired")).isOne();
        assertThat(inspections.processNextAnalysis()).isFalse();
        assertThat(inspections.getInspection(id).getInspectionStatus()).isEqualTo("analysis_failed");
        var retry = inspections.queueRetry(id, pending.getAnalysisId());
        REPLY.set(new Reply(503, "{}"));
        assertThat(inspections.processNextAnalysis()).isTrue();
        assertThat(inspections.queueRetry(id, pending.getAnalysisId()).getInspectionStatus()).isEqualTo("analysis_failed");
        assertThat(inspections.retryAnalysis(id).getInspectionStatus()).isEqualTo("analysis_failed");
        var second = inspections.queueInspection(request(305, "e".repeat(32)), photo(Color.RED), admin);
        assertThat(second.getBeforeFileId()).isNull();
        inspections.cancelAnalysis(second.getInspectionId(), second.getAnalysisId());
        var third = inspections.queueInspection(request(305, "f".repeat(32)), photo(Color.WHITE), admin);
        assertThat(third.getBeforeFileId()).isNull();
        inspections.cancelAnalysis(third.getInspectionId(), third.getAnalysisId());
        assertThat(inspections.queueRetry(id, retry.getAnalysisId()).getInspectionStatus()).isEqualTo("analysis_pending");
        REPLY.set(Reply.success(0, true, false, "[]", "기준 사진"));
        assertThat(inspections.processNextAnalysis()).isTrue();
        assertThat(inspections.getInspection(id).getInspectionStatus()).isEqualTo("completed");
    }

    private static MockMultipartFile photo(Color color) throws IOException {
        var png = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        png.setRGB(1, 1, color.getRGB());
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(png, "png", buffer);
        return new MockMultipartFile("afterImage", "fixture.png", "image/png", buffer.toByteArray());
    }

    private static HttpServer startAiStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(command -> Thread.startVirtualThread(command));
            server.createContext("/api/v1/ai/inspections/image-compare", exchange -> {
                try (exchange) {
                    CALLS.incrementAndGet();
                    LAST_BODY.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    Reply reply = REPLY.get();
                    var pause = PAUSE.getAndSet(null);
                    if (pause != null) {
                        pause.started().countDown();
                        try {
                            if (!pause.resume().await(15, TimeUnit.SECONDS)) {
                                throw new IOException("Analysis was not released");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException(e);
                        }
                    }
                    byte[] response = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(reply.status(), response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Reply(int status, String body) {
        static Reply success(int percent, boolean first, boolean significant, String issues, String summary) {
            return new Reply(200, """
                    {"change_percent":%s,"is_first_inspection":%s,"has_significant_change":%s,
                     "detected_issues":%s,"ai_summary":"%s"}
                    """.formatted(percent, first, significant, issues, summary));
        }
    }
}
