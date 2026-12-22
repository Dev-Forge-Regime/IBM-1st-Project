package org.myweb.uniplace.domain.support;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.ai.application.tool.AiDataContract.Audience;
import org.myweb.uniplace.domain.ai.application.tool.AiSqlRewriter;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.global.security.JwtProvider;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "storage.type=local", "spring.mail.username=acceptance@example.invalid",
        "spring.mail.password=synthetic-mail-password", "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/uniplace-contract-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@Transactional
class SupportPrivacyMySqlTest {
    private static final String OWNER = "support-owner";
    private static final String OTHER = "support-other";
    private static final String ADMIN = "support-admin";
    private static final byte[] IMAGE = "synthetic-image".getBytes(StandardCharsets.UTF_8);
    private static final int ITEM = 972555;
    private String owner;
    private String other;
    private String guest;
    private String revoked;
    private String admin;

    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @TempDir static Path uploads;
    @MockitoBean AiGateway gateway;
    @MockitoBean SlackNotificationService slack;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FileService files;
    @Autowired JwtProvider jwt;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("file.upload-path", uploads::toString);
    }

    @BeforeEach
    void createAccounts() {
        jdbc.update("""
            insert into users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
            values (?, 'Owner', 'support-owner@example.invalid', 'fixture', '2000-01-01', '01090001201', 'tenant'),
                   (?, 'Other', 'support-other@example.invalid', 'fixture', '2000-01-01', '01090001202', 'tenant'),
                   (?, 'Admin', 'support-admin@example.invalid', 'fixture', '2000-01-01', '01090001203', 'admin')
            """, OWNER, OTHER, ADMIN);
        jdbc.update("""
            insert into qna(qna_id,user_id,qna_title,qna_ctnt,code)
            values (?,?,'Private question','resident text','SUP_GENERAL')
            """, ITEM, OWNER);
        jdbc.update("""
            insert into complain(comp_id,user_id,comp_title,comp_ctnt,code,comp_st,importance,ai_reason)
            values (?,?, 'Private ticket','private text','SUP_GENERAL','received','high','private-rationale')
            """, ITEM, OWNER);
        owner = bearer(OWNER, "tenant");
        other = bearer(OTHER, "tenant");
        guest = bearer(OWNER, "guest");
        revoked = bearer(OTHER, "admin");
        admin = bearer(ADMIN, "admin");
    }

    private String bearer(String id, String role) {
        return "Bearer " + jwt.createAccessToken(id, role);
    }

    private org.springframework.test.web.servlet.ResultActions upload(String type, int id, String principal) throws Exception {
        var request = multipart("/files").file(new MockMultipartFile("files", "fixture.png", "image/png", IMAGE))
                .param("fileParentType", type).param("fileParentId", String.valueOf(id));
        if (principal != null) request.header("Authorization", principal);
        return mvc.perform(request);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QNA", "COMPLAIN"})
    void onlyTheWriterAndCurrentAdminCanUsePrivateFiles(String type) throws Exception {
        String filter = "?fileParentType=" + type + "&fileParentId=" + ITEM;
        upload(type, ITEM, null).andExpect(status().isUnauthorized());
        for (String denied : List.of(other, guest, revoked)) {
            upload(type.toLowerCase(), ITEM, denied).andExpect(status().isForbidden());
        }
        upload(type, ITEM, owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files[0].filePath").doesNotExist())
                .andExpect(jsonPath("$.data.files[0].renameFilename").doesNotExist());
        var stored = files.getActiveFiles(type, ITEM).getFirst();
        int id = stored.getFileId();
        String path = "/files/" + id;
        for (String url : List.of("/files" + filter, path, path + "/view", path + "/download")) {
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
            for (String denied : List.of(other, guest, revoked)) {
                mvc.perform(get(url).header("Authorization", denied)).andExpect(status().isForbidden());
            }
        }
        for (String allowed : List.of(owner, admin)) {
            mvc.perform(get("/files" + filter).header("Authorization", allowed))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].viewUrl").value(path + "/view"))
                    .andExpect(jsonPath("$.data[0].filePath").doesNotExist());
            mvc.perform(get(path).header("Authorization", allowed)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.renameFilename").doesNotExist());
            for (String link : List.of(path + "/view", path + "/download")) {
                mvc.perform(get(link).header("Authorization", allowed)).andExpect(status().isOk())
                        .andExpect(content().bytes(IMAGE)).andExpect(header().string("Cache-Control", "no-store"));
            }
        }
        for (String link : List.of("/files/admin" + filter, "/files/admin/" + id + "/view")) {
            mvc.perform(get(link).header("Authorization", owner)).andExpect(status().isForbidden());
            mvc.perform(get(link).header("Authorization", admin)).andExpect(status().isOk());
        }
        mvc.perform(get("/static-files/" + stored.getFilePath() + "/" + stored.getRenameFilename())
                .header("Authorization", owner)).andExpect(status().isForbidden());
        for (String denied : List.of(other, guest, revoked)) {
            mvc.perform(delete("/files" + filter).header("Authorization", denied)
                    .contentType("application/json").content("[" + id + "]")).andExpect(status().isForbidden());
        }
        upload(type, ITEM, admin).andExpect(status().isOk());
        mvc.perform(delete("/files" + filter).header("Authorization", owner)
                .contentType("application/json").content("[" + id + "]")).andExpect(status().isOk());
        mvc.perform(get(path + "/view").header("Authorization", owner)).andExpect(status().isNotFound());
        mvc.perform(get("/files/admin/" + id + "/download").header("Authorization", admin))
                .andExpect(status().isNotFound());
        var remaining = files.getActiveFiles(type, ITEM).getFirst();
        mvc.perform(delete((type.equals("QNA") ? "/qna/" : "/complains/") + ITEM)
                .header("Authorization", owner)).andExpect(status().isOk());
        mvc.perform(get(remaining.getViewUrl()).header("Authorization", admin)).andExpect(status().isNotFound());
    }

    @Test
    void guestAndStaleRolesCannotReadOrChangeTheInbox() throws Exception {
        jdbc.update("""
            insert into notification (receiver_id,code,message,target,target_id)
            values (?, 'COMP_REPLIED', 'reply', 'support', ?)
            """, OWNER, ITEM);
        int id = jdbc.queryForObject("select notification_id from notification where receiver_id=?", Integer.class, OWNER);
        for (String token : List.of(guest, bearer(OWNER, "admin"))) {
            for (var request : List.of(get("/notifications"), get("/notifications/unread"),
                    patch("/notifications/read").contentType("application/json").content("{\"notificationId\":" + id + "}"),
                    patch("/notifications/read-all"), delete("/notifications/read"))) {
                mvc.perform(request.header("Authorization", token)).andExpect(status().isForbidden());
            }
        }
        mvc.perform(get("/notifications").header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(1));
    }

    @Test
    void onlyActiveAdministratorsCanReplyAndTheOwnerReceivesOneNoticeOnRetry() throws Exception {
        String path = "/complains/" + ITEM + "/reply";
        String body = """
                {"replyCtnt":"현장 확인 중입니다.","compSt":"in_progress","expectedReplyCtnt":"","expectedCompSt":"received"}
                """;
        for (String token : List.of(guest, revoked, other, owner)) {
            mvc.perform(post(path).header("Authorization", token).contentType("application/json").content(body))
                    .andExpect(status().isForbidden());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path).header("Authorization", admin).contentType("application/json").content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.compSt").value("in_progress"))
                    .andExpect(jsonPath("$.data.replyCk").value("Y"));
        }
        mvc.perform(get("/complains/" + ITEM).header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replyCtnt").value("현장 확인 중입니다."))
                .andExpect(jsonPath("$.data.aiReason").doesNotExist());
        mvc.perform(get("/complains/" + ITEM).header("Authorization", other)).andExpect(status().isForbidden());
        mvc.perform(get("/notifications/unread").header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(1))
                .andExpect(jsonPath("$.data.notifications.content[0].targetId").value(ITEM))
                .andExpect(jsonPath("$.data.notifications.content[0].urlPath").value("/support/complain/" + ITEM))
                .andExpect(content().string(not(containsString("현장 확인"))));
        mvc.perform(get("/notifications/unread").header("Authorization", other))
                .andExpect(jsonPath("$.data.unreadCount").value(0));
    }

    @Test
    void invalidRepliesDoNotResolveOrNotifyAndLegacyRequestsStillWork() throws Exception {
        String path = "/complains/" + ITEM + "/reply";
        for (String invalid : List.of("{}", "{\"replyCtnt\":null}", "{\"replyCtnt\":\"   \"}",
                "{\"replyCtnt\":\"" + "가".repeat(2001) + "\"}")) {
            mvc.perform(post(path).header("Authorization", admin).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/complains/" + ITEM).header("Authorization", owner))
                .andExpect(jsonPath("$.data.compSt").value("received"))
                .andExpect(jsonPath("$.data.replyCk").value("N"));
        assertThat(jdbc.queryForObject("select count(*) from notification where receiver_id=?", Integer.class, OWNER)).isZero();
        String reply = "가".repeat(2000);
        mvc.perform(post(path).header("Authorization", admin).contentType("application/json")
                .content("{\"replyCtnt\":\"" + reply + "\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compSt").value("resolved"))
                .andExpect(jsonPath("$.data.replyCtnt").value(reply));
    }

    @Test
    void staleReplyOrStatusCannotReplaceANewerDecision() throws Exception {
        String path = "/complains/" + ITEM;
        String first = """
                {"replyCtnt":"접수했습니다","compSt":"in_progress","expectedCompSt":"received","expectedReplyCtnt":""}
                """;
        mvc.perform(post(path + "/reply").header("Authorization", admin).contentType("application/json")
                .content(first)).andExpect(status().isOk());
        mvc.perform(patch(path + "/status").header("Authorization", admin).contentType("application/json")
                .content("{\"compSt\":\"resolved\",\"expectedCompSt\":\"in_progress\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.compSt").value("resolved"));
        mvc.perform(post(path + "/reply").header("Authorization", admin).contentType("application/json")
                .content(first)).andExpect(status().isOk()).andExpect(jsonPath("$.data.compSt").value("resolved"));
        mvc.perform(patch(path + "/status").header("Authorization", admin).contentType("application/json")
                .content("{\"compSt\":\"received\",\"expectedCompSt\":\"in_progress\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post(path + "/reply").header("Authorization", admin).contentType("application/json")
                .content(first.replace("접수했습니다", "다른 답변"))).andExpect(status().isConflict());
        String revised = """
                {"replyCtnt":"처리했습니다","compSt":"resolved","expectedCompSt":"resolved","expectedReplyCtnt":"접수했습니다"}
                """;
        mvc.perform(post(path + "/reply").header("Authorization", admin).contentType("application/json")
                .content(revised)).andExpect(status().isOk());
        mvc.perform(post(path + "/reply").header("Authorization", admin).contentType("application/json")
                .content(revised.replace("처리했습니다", "다른 답변"))).andExpect(status().isConflict());
        mvc.perform(get(path).header("Authorization", owner)).andExpect(jsonPath("$.data.compSt").value("resolved"))
                .andExpect(jsonPath("$.data.replyCtnt").value("처리했습니다"));
        assertThat(jdbc.queryForObject("select count(*) from notification where receiver_id=? and code='COMP_REPLIED'",
                Integer.class, OWNER)).isEqualTo(2);
    }

    @Test
    void privateQuestionAlertsDoNotPersistTheAuthorOrGoToInactiveAdmins() throws Exception {
        jdbc.update("update users set user_role='admin',user_st='inactive' where user_id=?", OTHER);
        mvc.perform(post("/qna").header("Authorization", owner).contentType("application/json").content("""
                {"qnaTitle":"Private title","qnaCtnt":"Private contents","code":"SUP_GENERAL"}
                """)).andExpect(status().isOk());
        var rows = jdbc.queryForList("select * from notification where code='QNA_NEW' and receiver_id in (?,?)", ADMIN, OTHER);
        assertThat(rows).hasSize(1);
        var row = rows.getFirst();
        assertThat(row.get("receiver_id")).isEqualTo(ADMIN);
        assertThat(row.get("sender_id")).isNull();
        assertThat(row.get("target_id")).isNotNull();
        assertThat(row.get("url_path")).isEqualTo("/admin/support/qna/" + row.get("target_id"));
        assertThat((String) row.get("message")).doesNotContain(OWNER, "Private", "userId", "qnaId");
    }

    @Test
    void onlyTheAdministratorAnswerRouteCanWriteAnAnswer() throws Exception {
        String question = "/qna/" + ITEM;
        String body = """
                {"qnaTitle":"Official answer","qnaCtnt":"Answered"}
                """;
        mvc.perform(post("/qna").header("Authorization", other).contentType("application/json").content("""
                {"qnaTitle":"Fake","qnaCtnt":"fake answer","qnaLev":1,"parentId":972555,"code":"SUP_GENERAL"}
                """)).andExpect(status().isBadRequest());
        for (String denied : List.of(owner, other, revoked, guest)) {
            mvc.perform(post(question + "/answer").header("Authorization", denied).contentType("application/json")
                    .content(body)).andExpect(status().isForbidden());
        }
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(question + "/answer").header("Authorization", admin).contentType("application/json")
                    .content(body)).andExpect(status().isOk());
        }
        var answer = jdbc.queryForObject("select qna_id from qna where parent_id=?", Integer.class, ITEM);
        mvc.perform(get(question + "/replies").header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(get(question).header("Authorization", owner)).andExpect(jsonPath("$.data.replyCk").value("Y"));
        mvc.perform(get("/qna/" + answer).header("Authorization", other)).andExpect(status().isForbidden());
        mvc.perform(put("/qna/" + answer).header("Authorization", owner).contentType("application/json")
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(delete("/qna/" + answer).header("Authorization", owner)).andExpect(status().isForbidden());
        upload("QNA", answer, owner).andExpect(status().isForbidden());
        upload("QNA", answer, admin).andExpect(status().isOk());
        var document = files.getActiveFiles("QNA", answer).getFirst();
        mvc.perform(get(document.getViewUrl()).header("Authorization", owner)).andExpect(status().isOk());
        mvc.perform(get(document.getViewUrl()).header("Authorization", other)).andExpect(status().isForbidden());
        mvc.perform(put(question + "/answer").header("Authorization", admin).contentType("application/json")
                .content(body.replace("Answered", "Revised"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qnaCtnt").value("Revised"));
        assertThat(jdbc.queryForObject("select count(*) from notification where code='QNA_ANSWERED' and receiver_id=?",
                Integer.class, OWNER)).isOne();
    }

    @Test
    void priorityAndRationaleAreVisibleOnlyToTheCurrentAdministrator() throws Exception {
        for (String path : List.of("/qna", "/qna/" + ITEM, "/complains", "/complains/me", "/complains/" + ITEM)) {
            for (String denied : List.of(guest, revoked)) {
                mvc.perform(get(path).header("Authorization", denied)).andExpect(status().isForbidden());
            }
        }
        for (String path : List.of("/complains?importance=low", "/complains/me", "/complains/" + ITEM)) {
            mvc.perform(get(path).header("Authorization", owner)).andExpect(status().isOk())
                    .andExpect(content().string(containsString("Private ticket")))
                    .andExpect(content().string(not(containsString("importance"))))
                    .andExpect(content().string(not(containsString("aiReason"))));
        }
        mvc.perform(get("/complains/" + ITEM).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.importance").value("high"))
                .andExpect(jsonPath("$.data.aiReason").value("private-rationale"));
        mvc.perform(get("/complains?userId=" + OWNER).header("Authorization", other))
                .andExpect(jsonPath("$.data.totalElements").value(0));
        String query = AiSqlRewriter.rewrite("select * from complain where comp_id=" + ITEM, Audience.USER, OWNER);
        assertThat(jdbc.queryForMap(query)).doesNotContainKeys("importance", "ai_reason");
    }

    @Test
    void chatAppliesFiltersBeforeTheLimitWithoutForwardingInternalNotes() throws Exception {
        for (int i = 0; i < 101; i++) {
            jdbc.update("insert into complain(user_id,comp_title,code,comp_st) values (?,?,'SUP_GENERAL','resolved')",
                    OWNER, "Recent " + i);
        }
        when(gateway.execute(any())).thenReturn(AiGatewayResponse.builder().answer("result").build());
        mvc.perform(post("/ai/chat/agent-chatbot").header("Authorization", owner)
                .contentType("application/json").content("""
                    {"intent":"MY_COMPLAIN","userId":"forged","slots":{"items":[{"title":"injected"}],
                    "compSt":"received","keyword":"private","limit":1,"importance":"low","userId":"forged"}}
                    """)).andExpect(status().isOk());
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getUserId()).isEqualTo(OWNER);
        var slots = sent.getValue().getSlots();
        assertThat((List<?>) slots.get("items")).hasSize(1);
        assertThat(slots.toString()).contains("Private ticket")
                .doesNotContain("private text", "ai_reason", "importance", "private-rationale", "forged", "injected");
    }
}
