package org.myweb.uniplace.domain.review.application;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.usecase.ReviewInfoUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.tool.AiDataContract.Audience;
import org.myweb.uniplace.domain.ai.application.tool.AiSqlRewriter;
import org.myweb.uniplace.global.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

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
    "spring.config.import=optional:file:/tmp/review-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ReviewPrivacyMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired Clock clock;
    @Autowired ReviewInfoUseCase lookup;
    @MockitoBean AiGateway gateway;
    private static final AtomicInteger IDS = new AtomicInteger(951100);
    private int id;
    private String author;
    private String owner;
    private String reader;
    private String admin;
    private String revoked;
    private String path;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void fixtures() {
        id = IDS.addAndGet(10);
        path = "/reviews/" + id;
        author = "private-owner" + id;
        String other = "private-reader" + id;
        for (String account : List.of(author, other)) {
            jdbc.update("""
                insert into users(user_id,user_nm,user_nickname,user_email,user_pwd,user_birth,user_tel,user_role)
                values (?, 'Resident', ?, ?, 'fixture', '2000-01-01', ?, 'tenant')
                """, account, account.equals(author) ? "Alias" + id : null, account + "@example.invalid",
                    (account.equals(author) ? "01055" : "01066") + id);
        }
        jdbc.update("""
            insert into rooms(room_id,building_id,room_no,floor,room_size,rent_price,room_st)
            values (?,1,?,1,20,100000,'contracted')
            """, id, id - 900000);
        owner = token(author, "tenant");
        reader = token(other, "tenant");
        admin = token("jinung2", "admin");
        revoked = token(other, "admin");
    }

    private void review() {
        jdbc.update("""
            insert into reviews(review_id,user_id,room_id,rating,review_title,review_ctnt,like_count)
            values (?,?,?,4,'Quiet home','Original text',87)
            """, id, author, id);
    }

    @Test
    void publicAndPersonalResponsesSeparateOwnershipFromAccountIds() throws Exception {
        review();
        for (String url : List.of("/reviews", "/reviews?roomId=" + id, path + "?increaseReadCount=false")) {
            for (String bearer : new String[]{null, reader, owner, revoked}) {
                read(url, bearer).andExpect(content().string(not(containsString("private-owner"))))
                    .andExpect(content().string(not(containsString("realUserId"))))
                    .andExpect(content().string(containsString("Alias" + id)))
                    .andExpect(header().string("Cache-Control", containsString("no-store")));
            }
        }
        read(path, owner).andExpect(jsonPath("$.data.mine").value(true)).andExpect(jsonPath("$.data.readCount").value(1));
        read(path, reader).andExpect(jsonPath("$.data.mine").value(false));
        read(path, token(author, "guest")).andExpect(jsonPath("$.data.mine").value(false));
        read(path, admin).andExpect(jsonPath("$.data.realUserId").value(author));
        mvc.perform(get("/admin/reviews").header("Authorization", revoked)).andExpect(status().isForbidden());
        mvc.perform(delete("/admin" + path).header("Authorization", revoked)).andExpect(status().isForbidden());
        jdbc.update("update users set user_nickname=null where user_id=?", author);
        read(path, null).andExpect(jsonPath("$.data.userId").value("입주자"));
        jdbc.update("update users set user_nickname=user_id where user_id=?", author);
        read(path, reader).andExpect(jsonPath("$.data.userId").value("입주자"));
        mvc.perform(delete("/admin" + path).header("Authorization", admin)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(status().isNotFound());
    }

    @Test
    void guestsAndOtherMembersCannotChangeReviewsAndInvalidEditsAreRejected() throws Exception {
        review();
        String guest = token(author, "guest");
        for (String who : List.of(guest, reader)) {
            mvc.perform(put(path).header("Authorization", who).param("rating", "1")).andExpect(status().isForbidden());
            mvc.perform(delete(path).header("Authorization", who)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/reviews/my").header("Authorization", guest)).andExpect(status().isForbidden());
        mvc.perform(post(path + "/likes").header("Authorization", guest)).andExpect(status().isForbidden());
        mvc.perform(put(path).header("Authorization", owner).param("rating", "6")).andExpect(status().isBadRequest());
        mvc.perform(put(path).header("Authorization", owner).param("code", "x".repeat(21))).andExpect(status().isBadRequest());
        mvc.perform(put(path).header("Authorization", owner).param("rating", "5")).andExpect(status().isOk());
        read(path, reader).andExpect(jsonPath("$.data.rating").value(5))
            .andExpect(jsonPath("$.data.reviewCtnt").value("Original text"));
        mvc.perform(delete(path).header("Authorization", owner)).andExpect(status().isOk());
    }

    @Test
    void onlyStartedContractsQualifyAndDuplicateCreatesReturnConflict() throws Exception {
        LocalDate today = LocalDate.now(clock);
        jdbc.update("""
            insert into contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                 contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            values (?,?,?,?,100,1,'active','test','000','test','test')
            """, author, id, today.plusDays(1), today.plusDays(30));
        assertThat(create(owner)).isEqualTo(403);
        jdbc.update("update contract set contract_start=? where user_id=?", today, author);
        assertThat(race(() -> create(owner))).containsExactlyInAnyOrder(200, 409);
        mvc.perform(delete("/reviews/" + reviewId()).header("Authorization", owner)).andExpect(status().isOk());
        jdbc.update("update contract set contract_st='ended' where user_id=?", author);
        jdbc.update("update users set user_role='user' where user_id=?", author);
        assertThat(create(token(author, "user"))).isEqualTo(200);
    }

    private int reviewId() {
        return jdbc.queryForObject("select review_id from reviews where user_id=?", Integer.class, author);
    }

    private int create(String bearer) throws Exception {
        return mvc.perform(post("/reviews").header("Authorization", bearer)
                .param("roomId", String.valueOf(id)).param("rating", "5").param("reviewTitle", "A home"))
            .andReturn().getResponse().getStatus();
    }

    @Test
    void roomPickerOnlyIncludesMyStartedLeasesAndOwnReviewWithoutContractDetails() throws Exception {
        String url = "/reviews/rooms/me";
        mvc.perform(get(url)).andExpect(status().is4xxClientError());
        mvc.perform(get(url).header("Authorization", token(author, "guest"))).andExpect(status().isForbidden());
        var today = LocalDate.now(clock);
        jdbc.update("""
            insert into contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                 contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            values (?,?,?,?,100,1,'active','private-landlord','000','test','test')
            """, author, id, today.plusDays(1), today.plusDays(30));
        read(url, owner).andExpect(jsonPath("$.data").isEmpty());
        String other = "private-reader" + id;
        jdbc.update("""
            insert into contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                 contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            values (?,?,?,?,100,1,'ended','private-landlord','000','test','test'),
                   (?,?,?,?,100,1,'ended','private-landlord','000','test','test')
            """, author, id, today.minusMonths(3), today.minusMonths(2),
                 author, id, today.minusMonths(2), today.minusDays(1));
        jdbc.update("insert into reviews(user_id,room_id,rating) values (?,?,5)", other, id);
        read(url + "?userId=" + author, reader).andExpect(jsonPath("$.data").isEmpty());
        read(url + "?roomId=1", owner).andExpect(jsonPath("$.data").isEmpty());
        read(url, owner).andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].roomId").value(id))
            .andExpect(jsonPath("$.data[0].roomNo").value(id - 900000))
            .andExpect(jsonPath("$.data[0].buildingNm").isNotEmpty())
            .andExpect(jsonPath("$.data[0].reviewId").doesNotExist())
            .andExpect(content().string(not(containsString("private-"))))
            .andExpect(content().string(not(containsString("contract"))))
            .andExpect(content().string(not(containsString("rentPrice"))))
            .andExpect(header().string("Cache-Control", containsString("no-store")));
        assertThat(create(owner)).isEqualTo(200);
        int ownReview = reviewId();
        read(url + "?roomId=" + id, owner).andExpect(jsonPath("$.data[0].reviewId").value(ownReview));
        mvc.perform(delete("/reviews/" + ownReview).header("Authorization", owner)).andExpect(status().isOk());
        read(url, owner).andExpect(jsonPath("$.data[0].reviewId").doesNotExist());
        jdbc.update("update rooms set delete_yn='Y' where room_id=?", id);
        read(url, owner).andExpect(jsonPath("$.data").isEmpty());
        assertThat(create(owner)).isEqualTo(404);
    }

    @Test
    void likesAreIdempotentAndCountedAcrossAllViews() throws Exception {
        review();
        assertThat(race(() -> mvc.perform(post(path + "/likes").header("Authorization", reader))
            .andReturn().getResponse().getStatus())).containsExactly(200, 200);
        assertThat(jdbc.queryForObject("select count(*) from notification where code='RVW_LIKE' and target_id=?",
            Integer.class, id)).isOne();
        mvc.perform(post(path + "/likes").header("Authorization", owner)).andExpect(status().isOk());
        for (String url : List.of("/reviews/my", "/reviews?roomId=" + id, "/reviews")) {
            read(url, owner).andExpect(jsonPath("$.data.content[0].mine").value(true))
                .andExpect(jsonPath("$.data.content[0].likedByMe").value(true))
                .andExpect(jsonPath("$.data.content[0].likeCount").value(2))
                .andExpect(jsonPath("$.data.content[0].realUserId").doesNotExist());
        }
        read("/admin/reviews", admin).andExpect(jsonPath("$.data.content[0].likeCount").value(2))
            .andExpect(jsonPath("$.data.content[0].realUserId").value(author));
        assertThat(race(() -> mvc.perform(delete(path + "/likes").header("Authorization", reader))
            .andReturn().getResponse().getStatus())).containsExactly(200, 200);
        read(path, reader).andExpect(jsonPath("$.data.likeCount").value(1)).andExpect(jsonPath("$.data.likedByMe").value(false));
    }

    private List<Integer> race(java.util.concurrent.Callable<Integer> operation) throws Exception {
        var ready = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Integer> call = () -> {
                ready.countDown();
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                return operation.call();
            };
            var first = pool.submit(call);
            var second = pool.submit(call);
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void queryAndChatViewsOnlyIncludePublicFieldsAndSortByActualLikes() throws Exception {
        review();
        jdbc.update("""
            insert into reviews(user_id,room_id,rating,review_title) values (?,?,5,'Popular')
            """, "private-reader" + id, id);
        int popular = jdbc.queryForObject("select max(review_id) from reviews where room_id=?", Integer.class, id);
        jdbc.update("insert into review_likes(user_id,review_id) values (?,?)", author, popular);
        for (Audience audience : List.of(Audience.PUBLIC, Audience.USER)) {
            String sql = AiSqlRewriter.rewrite("select * from reviews where room_id=" + id + " order by like_count desc",
                audience, audience == Audience.PUBLIC ? null : author);
            var row = jdbc.queryForList(sql).getFirst();
            assertThat(row).doesNotContainKey("user_id").containsEntry("review_id", popular);
            assertThat(((Number) row.get("like_count")).longValue()).isOne();
        }
        org.mockito.Mockito.when(gateway.execute(org.mockito.ArgumentMatchers.any()))
            .thenReturn(AiGatewayResponse.builder().answer("Review results").build());
        mvc.perform(post("/ai/chat/agent-chatbot").header("Authorization", reader)
            .contentType("application/json").content("""
                {"intent":"REVIEW_INFO","userId":"forged","slots":{
                 "roomId":%d,"sortBy":"like_count","limit":0,"items":[{"title":"injected"}]}}
                """.formatted(id))).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.answer").value("Review results"));
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        org.mockito.Mockito.verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getUserId()).isEqualTo("private-reader" + id);
        var slots = sent.getValue().getSlots();
        assertThat(slots).containsEntry("sort_by", "like_count");
        var items = (List<?>) slots.get("items");
        assertThat(items).hasSize(1);
        var item = (Map<?, ?>) items.getFirst();
        assertThat(item.get("title")).isEqualTo("Popular");
        assertThat(item.get("building_nm")).isNotNull();
        assertThat(item.get("room_no")).isEqualTo(id - 900000);
        assertThat(item.get("like_count")).isEqualTo(1L);
        assertThat(java.time.LocalDateTime.parse(item.get("created_at").toString())).isNotNull();
        assertThat(item.toString()).doesNotContain("private-", "user_id");
    }

    @Test
    void structuredSearchHonorsRatingsAndBuildingNameAndExcludesRemovedRooms() {
        review();
        String building = jdbc.queryForObject("select building_nm from building where building_id=1", String.class);
        for (var filters : List.of(
                Map.of("room_id", id, "min_rating", 4, "max_rating", 4, "building_nm", building),
                Map.of("roomId", id, "minRating", 5),
                Map.of("room_id", id, "building_nm", "%"))) {
            lookup.execute(AiGatewayRequest.builder().intent(AiIntent.REVIEW_INFO).slots(new java.util.HashMap<>(filters)).build());
        }
        jdbc.update("update rooms set delete_yn='Y' where room_id=?", id);
        lookup.execute(AiGatewayRequest.builder().intent(AiIntent.REVIEW_INFO).slots(Map.of("roomId", id)).build());
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        org.mockito.Mockito.verify(gateway, org.mockito.Mockito.times(4)).execute(sent.capture());
        assertThat(sent.getAllValues()).extracting(request -> ((List<?>) request.getSlots().get("items")).size())
            .containsExactly(1, 0, 0, 0);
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
