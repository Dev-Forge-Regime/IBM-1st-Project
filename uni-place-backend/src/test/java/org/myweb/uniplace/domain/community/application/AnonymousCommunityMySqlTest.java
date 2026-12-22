package org.myweb.uniplace.domain.community.application;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.tool.AiDataContract.Audience;
import org.myweb.uniplace.domain.ai.application.tool.AiSqlRewriter;
import org.myweb.uniplace.global.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "storage.type=local", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "billing.notice-cron=-", "contract.status-transition-cron=-", "payment.reconcile.enabled=false",
    "spring.config.import=optional:file:/tmp/community-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@Transactional
class AnonymousCommunityMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    private static final String POST = "/boards/951001";
    private static final String REPLIES = POST + "/replies";
    private static final String CHILDREN = REPLIES + "/951010/children";
    private String owner;
    private String reader;
    private String admin;
    private String revoked;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void fixtures() {
        jdbc.update("""
            insert into users(user_id,user_nm,user_nickname,user_email,user_pwd,user_birth,user_tel,user_role)
            values ('private-owner','Owner','HiddenAuthor','anon1@example.invalid','fixture','2000-01-01','01055550001','tenant'),
                   ('private-reader','Reader','HiddenReader','anon2@example.invalid','fixture','2000-01-01','01055550002','tenant')
            """);
        jdbc.update("""
            insert into board(board_id,board_title,user_id,board_ctnt,code,anonymity,read_count)
            values (951001,'Private thread','private-owner','body','BOARD_FREE','Y',99999),
                   (951002,'Other thread','private-reader','body','BOARD_FREE','Y',0)
            """);
        jdbc.update("""
            insert into reply(reply_id,board_id,user_id,reply_ctnt,anonymity,parent_id,reply_lev,reply_seq)
            values (951010,951001,'private-reader','first','Y',null,1,1),
                   (951011,951001,'private-owner','second','Y',null,1,2),
                   (951012,951001,'private-reader','child','Y',951010,2,1),
                   (951013,951002,'private-owner','elsewhere','Y',null,1,1)
            """);
        owner = token("private-owner", "tenant");
        reader = token("private-reader", "tenant");
        admin = token("jinung2", "admin");
        revoked = token("private-reader", "admin");
    }

    @Test
    void listDetailSearchAndMyPostsKeepAnonymousAccountsOutOfJson() throws Exception {
        for (String path : List.of("/boards", "/boards?boardType=BOARD_FREE", "/boards/search?keyword=Private", POST)) {
            hidden(read(path, null)).andExpect(content().string(containsString("Private thread")));
            hidden(read(path, reader));
            hidden(read(path, revoked));
        }
        hidden(read(POST, owner)).andExpect(jsonPath("$.data.mine").value(true));
        hidden(read("/boards/me", owner)).andExpect(jsonPath("$.data.content[0].mine").value(true));
        hidden(read(POST, reader)).andExpect(jsonPath("$.data.mine").value(false));
        hidden(read(POST, token("private-owner", "guest"))).andExpect(jsonPath("$.data.mine").value(false));
        for (String search : List.of("userId&keyword=private-owner", "nickname&keyword=HiddenAuthor")) {
            read("/boards/search?searchType=" + search, reader).andExpect(jsonPath("$.data.totalElements").value(0));
        }
        read(POST, admin).andExpect(jsonPath("$.data.realUserId").value("private-owner"))
            .andExpect(jsonPath("$.data.realUserNickname").value("HiddenAuthor"))
            .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void anonymousRepliesUseThreadLocalNumbersAndIndependentOwnership() throws Exception {
        hidden(read(REPLIES, reader)).andExpect(jsonPath("$.data[0].anonymousNumber").value(1))
            .andExpect(jsonPath("$.data[0].mine").value(true))
            .andExpect(jsonPath("$.data[1].anonymousNumber").value(2))
            .andExpect(jsonPath("$.data[1].mine").value(false));
        hidden(read(CHILDREN, null)).andExpect(jsonPath("$.data[0].anonymousNumber").value(1));
        hidden(read("/boards/951002/replies", reader)).andExpect(jsonPath("$.data[0].anonymousNumber").value(1));
        hidden(read("/replies/me", reader)).andExpect(jsonPath("$.data.content[0].mine").value(true));
        hidden(read(REPLIES, revoked));
        read(CHILDREN, admin).andExpect(jsonPath("$.data[0].realUserId").value("private-reader"));
        mvc.perform(delete("/replies/951010").header("Authorization", owner)).andExpect(status().isForbidden());
        mvc.perform(delete("/replies/951012").header("Authorization", reader)).andExpect(status().isOk());
    }

    @Test
    void currentRoleIsRequiredForModerationAndNamedPostsStillDisplayTheNickname() throws Exception {
        for (String path : List.of(POST, "/admin" + POST, "/admin/replies/951010")) {
            mvc.perform(delete(path).header("Authorization", revoked)).andExpect(status().isForbidden());
        }
        jdbc.update("update board set anonymity='N' where board_id=951001");
        read(POST, reader).andExpect(jsonPath("$.data.userId").value("HiddenAuthor"))
            .andExpect(jsonPath("$.data.realUserId").doesNotExist());
        read("/boards/search?searchType=userId&keyword=private-owner", reader)
            .andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    void anonymousReplyNotificationsHideNewAndHistoricalSenders() throws Exception {
        for (String path : List.of(REPLIES, REPLIES + "/951011/children")) {
            mvc.perform(post(path).header("Authorization", reader).param("anonymity", "Y")
                .param("replyCtnt", "hello")).andExpect(status().isOk());
        }
        String filter = " where receiver_id='private-owner' and code in ('BRD_REPLY','BRD_REREPLY')";
        assertThat(jdbc.queryForObject("select count(*) from notification" + filter, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(sender_id) from notification" + filter, Integer.class)).isZero();
        jdbc.update("update notification set sender_id='private-reader'" + filter);
        String projected = AiSqlRewriter.rewrite("SELECT COUNT(sender_id) FROM notification"
            + " WHERE code IN ('BRD_REPLY','BRD_REREPLY')", Audience.ADMIN, "jinung2");
        assertThat(jdbc.queryForObject(projected, Integer.class)).isZero();
        for (String path : List.of("/notifications", "/notifications/unread")) {
            read(path, owner).andExpect(content().string(not(containsString("private-reader"))))
                .andExpect(content().string(containsString("BRD_REREPLY")));
        }
    }

    private ResultActions hidden(ResultActions response) throws Exception {
        return response.andExpect(content().string(not(containsString("private-"))))
            .andExpect(content().string(not(containsString("HiddenAuthor"))))
            .andExpect(content().string(not(containsString("HiddenReader"))));
    }

    private ResultActions read(String path, String bearer) throws Exception {
        var request = get(path);
        if (bearer != null) request.header("Authorization", bearer);
        return mvc.perform(request).andExpect(status().isOk());
    }

    private String token(String id, String role) {
        return "Bearer " + jwt.createAccessToken(id, role);
    }
}
