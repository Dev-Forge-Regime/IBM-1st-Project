package org.myweb.uniplace.domain.buildingaccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.myweb.uniplace.domain.buildingaccess.BuildingAccess.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "storage.type=local", "spring.mail.username=acceptance@example.invalid",
        "spring.mail.password=synthetic-mail-password", "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/delegation-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class BuildingAccessMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtProvider jwt;
    @MockitoBean BuildingStatusClient summaries;

    private static final String A = "/building-access/93001";
    private static final String B = "/building-access/93002";
    private static final String MANAGE = "/admin/buildings/93001/delegations";
    private static final String SECOND = "/admin/buildings/93002/delegations";
    private static final String EXPIRY = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS).toString();
    private String admin;
    private String viewer;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void fixtures() {
        admin = token("delegate-admin", "admin");
        viewer = token("delegate-reader", "user");
        if (db.queryForObject("SELECT COUNT(*) FROM building WHERE building_id=93001", Integer.class) == 0) {
            db.update("""
                    INSERT INTO users(user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role) VALUES
                    ('delegate-admin','Admin','a93001@example.invalid','fixture','2000-01-01','01099992201','admin'),
                    ('delegate-reader','Reader','r93001@example.invalid','fixture','2000-01-01','01099992202','user'),
                    ('delegate-tenant','Tenant','t93001@example.invalid','fixture','2000-01-01','01099992203','tenant')
                    """);
            db.update("INSERT INTO building(building_id,building_nm,building_addr) VALUES (93001,'North','N'),(93002,'South','S')");
            db.update("""
                    INSERT INTO rooms(room_id,room_no,floor,room_size,room_type,pet_allowed_yn,building_id,rent_price) VALUES
                    (93001,11,1,30,'one_room','N',93001,350000),(93002,22,2,30,'one_room','N',93002,350000)
                    """);
            // The same numeric IDs deliberately refer to different buildings across space types.
            db.update("""
                    INSERT INTO common_space(space_id,space_nm,building_id,space_floor)
                    VALUES (93001,'South hall',93002,2),(93002,'North hall',93001,2)
                    """);
            db.update("""
                    INSERT INTO contract(contract_id,user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                            lessor_nm,lessor_tel,lessor_addr,lessor_rrn,access_building_id)
                    SELECT room_id,'delegate-tenant',room_id,'2035-01-01','2035-06-01',350000,5,
                           'private','000','private','000000-0000000',building_id FROM rooms WHERE room_id IN (93001,93002)
                    """);
            db.update("""
                    INSERT INTO files(file_id,file_parent_type,file_parent_id,file_path,origin_filename,rename_filename,file_size,file_type)
                    VALUES (93001,'INSPECTION',0,'private','test.png','test.png',4,'png'),
                           (93002,'CONTRACT',93001,'private','test.pdf','test.pdf',4,'pdf')
                    """);
            for (int id : List.of(93001, 93002)) {
                for (String type : List.of("building", "room", "common_space")) {
                    int building = type.equals("common_space") ? 186003 - id : id;
                    db.update("""
                            INSERT INTO inspection(space_type,space_id,inspector_id,after_file_id,
                                inspection_st,inspection_memo,access_building_id)
                            VALUES (?,?,'delegate-admin',93001,'completed','private memo',?)
                            """, type, id, building);
                }
            }
        }
        db.update("DELETE FROM building_delegation WHERE building_id IN (93001,93002)");
        db.update("UPDATE users SET user_role='admin' WHERE user_id='delegate-admin'");
        db.update("UPDATE users SET user_st='active' WHERE user_id='delegate-reader'");
        db.update("UPDATE building SET delete_yn='N' WHERE building_id=93001");
        db.update("UPDATE rooms SET building_id=93001 WHERE room_id=93001");
        db.update("UPDATE common_space SET building_id=93001 WHERE space_id=93002");
    }

    private String token(String userId, String role) {
        return "Bearer " + jwt.createAccessToken(userId, role);
    }

    private String payload(String key, String scope, String expires) {
        return json.writeValueAsString(Map.of("requestId", key.repeat(32), "userId", "delegate-reader",
                "scope", scope, "expiresAt", expires));
    }

    private ResultActions grant(String url, String body) throws Exception {
        return mvc.perform(post(url).header("Authorization", admin).contentType("application/json").content(body));
    }

    private ResultActions read(String url, String token) throws Exception {
        return mvc.perform(get(url).header("Authorization", token));
    }

    private int id(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("data").path("delegationId").asInt();
    }

    @Test
    void onlySelectedBuildingsAndScopesExposeMinimalRowsWithoutDocumentsOrManagement() throws Exception {
        read(A + "/contracts", viewer).andExpect(status().isForbidden());
        grant(MANAGE, payload("a", "CONTRACT_READ", EXPIRY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.expiresAt").value(EXPIRY));
        grant(SECOND, payload("b", "INSPECTION_READ", EXPIRY)).andExpect(status().isOk());
        read("/building-access/me", viewer).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(header().string("Cache-Control", "no-store"));
        var contracts = read(A + "/contracts?userId=delegate-admin", viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1)).andExpect(jsonPath("$.data.content[0].roomNo").value(11))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(contracts).path("data").path("content").get(0).propertyNames())
                .containsExactlyInAnyOrder("contractId", "roomNo", "contractStatus", "contractStart", "contractEnd");
        var inspections = read(B + "/inspections?size=2&page=1", viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(3)).andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.content.length()").value(2)).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(inspections).path("data").path("content").get(0).propertyNames())
                .containsExactlyInAnyOrder("inspectionId", "spaceId", "spaceType", "inspectionStatus", "createdAt");
        read(B + "/inspections?page=2&size=2", viewer)
                .andExpect(jsonPath("$.data.content[0].spaceType").value("common_space"))
                .andExpect(jsonPath("$.data.content[0].spaceId").value(93001));
        for (String path : List.of(A + "/inspections", B + "/contracts", MANAGE, "/admin/inspections",
                "/admin/contracts/93001", "/files/93001/view", "/files/93002/download")) {
            read(path, viewer).andExpect(status().isForbidden());
        }
        read(A + "/contracts?size=101", viewer).andExpect(status().isBadRequest());
        read(A + "/contracts?size=bad", viewer).andExpect(status().isBadRequest());
        String tenant = token("delegate-tenant", "tenant");
        read(A + "/contracts", tenant).andExpect(status().isForbidden());
        read("/contracts/me", tenant).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        read(B + "/contracts", admin).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    void replayCannotExtendOrRestoreAnExpiredOrRevokedGrant() throws Exception {
        String body = payload("c", "CONTRACT_READ", EXPIRY);
        int id = id(grant(MANAGE, body));
        assertThat(id(grant(MANAGE, body))).isEqualTo(id);
        grant(SECOND, body).andExpect(status().isConflict());
        grant(MANAGE, payload("d", "CONTRACT_READ", EXPIRY)).andExpect(status().isConflict());
        grant(MANAGE, payload("c", "INSPECTION_READ", EXPIRY)).andExpect(status().isConflict());
        mvc.perform(post(SECOND + "/" + id + "/revoke").header("Authorization", admin)).andExpect(status().isNotFound());
        String revoke = MANAGE + "/" + id + "/revoke";
        mvc.perform(post(revoke).header("Authorization", viewer)).andExpect(status().isForbidden());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(revoke).header("Authorization", admin)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("REVOKED"));
        }
        grant(MANAGE, body).andExpect(jsonPath("$.data.status").value("REVOKED"));
        read(A + "/contracts", viewer).andExpect(status().isForbidden());
        int next = id(grant(MANAGE, payload("d", "CONTRACT_READ", EXPIRY)));
        mvc.perform(post(revoke).header("Authorization", admin)).andExpect(status().isOk());
        read(A + "/contracts", viewer).andExpect(status().isOk());
        db.update("""
                UPDATE building_delegation SET granted_at = UTC_TIMESTAMP(6) - INTERVAL 1 HOUR,
                    expires_at = UTC_TIMESTAMP(6) WHERE delegation_id = ?
                """, next);
        read(A + "/contracts", viewer).andExpect(status().isForbidden());
        read("/building-access/me", viewer).andExpect(jsonPath("$.data").isEmpty());
        read(MANAGE, admin).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[0].status").value("EXPIRED"))
                .andExpect(jsonPath("$.data.content[1].status").value("REVOKED"));
        assertThat(db.queryForObject("SELECT revoked_by FROM building_delegation WHERE delegation_id=?", String.class, id))
                .isEqualTo("delegate-admin");
    }

    @Test
    void liveAccountAndBuildingChecksApplyToOldTokensAndInvalidInputs() throws Exception {
        String body = payload("e", "INSPECTION_READ", EXPIRY);
        mvc.perform(get("/building-access/me")).andExpect(status().isUnauthorized());
        read("/building-access/me", token("delegate-reader", "guest")).andExpect(status().isForbidden());
        for (String invalid : List.of(payload("e", "INSPECTION_READ", "2001-01-01T00:00:00Z"),
                payload("e", "INSPECTION_READ", "2031-01-01T09:00:00"), payload("e", "ADMIN", EXPIRY),
                body.replace("delegate-reader", "delegate-admin"), body.replace("delegate-reader", "unknown"))) {
            grant(MANAGE, invalid).andExpect(status().isBadRequest());
        }
        mvc.perform(post(MANAGE).header("Authorization", viewer).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        grant(MANAGE, body).andExpect(status().isOk());
        db.update("UPDATE users SET user_role='user' WHERE user_id='delegate-admin'");
        read(MANAGE, admin).andExpect(status().isForbidden());
        grant(SECOND, payload("f", "CONTRACT_READ", EXPIRY)).andExpect(status().isForbidden());
        read(B + "/contracts", admin).andExpect(status().isForbidden());
        db.update("UPDATE users SET user_st='inactive' WHERE user_id='delegate-reader'");
        read(A + "/inspections", viewer).andExpect(status().isUnauthorized());
        db.update("UPDATE users SET user_st='active' WHERE user_id='delegate-reader'");
        db.update("UPDATE building SET delete_yn='Y' WHERE building_id=93001");
        read(A + "/inspections", viewer).andExpect(status().isForbidden());
        read("/building-access/me", viewer).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void movingASpaceCannotTransferPriorRecordsIntoAnotherBuilding() throws Exception {
        db.update("UPDATE rooms SET building_id=93002 WHERE room_id=93001");
        db.update("UPDATE common_space SET building_id=93002 WHERE space_id=93002");
        for (String root : List.of(A, B)) {
            read(root + "/contracts", admin).andExpect(jsonPath("$.data.totalElements").value(root.equals(A) ? 0 : 1));
            read(root + "/inspections", admin).andExpect(jsonPath("$.data.totalElements").value(root.equals(A) ? 1 : 3));
        }
    }

    @Test
    void simultaneousSubmissionsProduceOneReceipt() throws Exception {
        String body = payload("f", "INSPECTION_READ", EXPIRY);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return id(grant(MANAGE, body)); });
            var second = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return id(grant(MANAGE, body)); });
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        read(MANAGE, admin).andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    void summaryChecksTheCurrentAdministratorAfterTheRemoteCall() throws Exception {
        when(summaries.summarize(any())).thenAnswer(invocation -> {
            db.update("UPDATE users SET user_role='user' WHERE user_id='delegate-admin'");
            return new Summary("obsolete");
        });
        mvc.perform(post(A + "/summary?scope=CONTRACT_READ").header("Authorization", admin))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data").doesNotExist());
        verify(summaries).summarize(new Counts(Scope.CONTRACT_READ, Map.of("requested", 1L)));
    }

    @Test
    void summaryUsesOnlyScopedCountsAndDiscardsTheAnswerAfterConcurrentRevocation() throws Exception {
        String url = A + "/summary?scope=INSPECTION_READ";
        int id = id(grant(MANAGE, payload("1", "INSPECTION_READ", EXPIRY)));
        mvc.perform(post(A + "/summary?scope=CONTRACT_READ").header("Authorization", viewer))
                .andExpect(status().isForbidden());
        mvc.perform(post(B + "/summary?scope=INSPECTION_READ").header("Authorization", viewer))
                .andExpect(status().isForbidden());
        mvc.perform(post(A + "/summary?scope=OTHER").header("Authorization", viewer)).andExpect(status().isBadRequest());
        verifyNoInteractions(summaries);
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(summaries.summarize(any())).thenAnswer(invocation -> {
            started.countDown();
            assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            return new Summary("obsolete");
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var response = pool.submit(() -> mvc.perform(post(url).header("Authorization", viewer)
                    .contentType("application/json").content("{\"counts\":{\"completed\":999}}")));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                mvc.perform(post(MANAGE + "/" + id + "/revoke").header("Authorization", admin)).andExpect(status().isOk());
                grant(MANAGE, payload("2", "INSPECTION_READ", EXPIRY)).andExpect(status().isOk());
            } finally {
                resume.countDown();
            }
            response.get(5, TimeUnit.SECONDS).andExpect(status().isForbidden()).andExpect(jsonPath("$.data").doesNotExist());
        }
        verify(summaries).summarize(new Counts(Scope.INSPECTION_READ, Map.of("completed", 3L)));
    }
}
