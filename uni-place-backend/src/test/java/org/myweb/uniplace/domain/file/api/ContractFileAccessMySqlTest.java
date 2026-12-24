package org.myweb.uniplace.domain.file.api;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.contract.application.ContractImageService;
import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.file.domain.entity.UploadFile;
import org.myweb.uniplace.global.security.JwtProvider;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.myweb.uniplace.global.storage.StorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "storage.type=local", "spring.mail.username=acceptance@example.invalid",
        "spring.mail.password=synthetic-mail-password", "payment.reconcile.enabled=false",
        "spring.config.import=optional:file:/tmp/uniplace-contract-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class ContractFileAccessMySqlTest {
    private static final String OWNER = "contract-fixture-owner";
    private static final String OTHER = "contract-fixture-other";
    private static final String ADMIN = "contract-fixture-admin";
    private static final String SYNTHETIC_NUMBER = "000000-0000000";
    private static final int CONTRACT_ID = 98041;
    private static final byte[] DOCUMENT = "%PDF-1.7 fixture".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SIGNATURE = "fixture signature bytes".getBytes(StandardCharsets.UTF_8);

    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @TempDir static Path uploads;
    @MockitoBean AiGateway gateway;
    @MockitoBean ContractImageService contractImages;
    @MockitoBean SlackNotificationService slack;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FileService files;
    @Autowired JwtProvider jwt;
    @Autowired EntityManager entityManager;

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
            values (?, 'Owner', 'contract-owner@example.invalid', 'fixture', '2000-01-01', '01090001201', 'tenant'),
                   (?, 'Other', 'contract-other@example.invalid', 'fixture', '2000-01-01', '01090001202', 'tenant'),
                   (?, 'Admin', 'contract-admin@example.invalid', 'fixture', '2000-01-01', '01090001203', 'admin')
            """, OWNER, OTHER, ADMIN);
    }

    @ParameterizedTest
    @CsvSource({"stay,stay", "stay,", "monthly_rent,monthly_rent", "monthly_rent,"})
    void applicationRecordsTheRoomTermsEvenForLegacyClients(String roomType, String submitted) throws Exception {
        int room = applicationRoom(roomType);
        var request = application(room);
        if (submitted != null) request.param("rentType", submitted);
        mvc.perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rentType").value(roomType))
                .andExpect(jsonPath("$.data.deposit").value(800000))
                .andExpect(jsonPath("$.data.rentPrice").value(70000));
        entityManager.flush();
        entityManager.clear();
        jdbc.update("update rooms set rent_type=? where room_id=?", roomType.equals("stay") ? "monthly_rent" : "stay", room);
        mvc.perform(get("/contracts/me").header("Authorization", bearer(OWNER, "tenant")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].rentType").value(roomType));
    }

    @ParameterizedTest
    @CsvSource({"stay,monthly_rent", "monthly_rent,stay"})
    void changedTermsRequireAReviewBeforeAContractOrSignatureIsSaved(String roomType, String submitted) throws Exception {
        int room = applicationRoom(roomType);
        mvc.perform(application(room).param("rentType", submitted))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CONTRACT_409"));
        assertThat(jdbc.queryForObject("select count(*) from contract where user_id=?", Integer.class, OWNER)).isZero();
        verifyNoInteractions(slack, contractImages);
    }

    @Test
    void aMonthlyApplicationMustIncludeAPaymentDayAndAcceptsTheLastDayOfFebruary() throws Exception {
        int room = applicationRoom("monthly_rent");
        mvc.perform(application(room, "2042-02-15", "2042-02-27", "31"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("CONTRACT_400_3"));
        verifyNoInteractions(slack, contractImages);
        mvc.perform(application(room, "2042-02-15", "2042-02-28", "31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentDay").value(31));
    }

    private int applicationRoom(String type) {
        int room = jdbc.queryForObject("select room_id from rooms where delete_yn='N' order by room_id limit 1", Integer.class);
        jdbc.update("update rooms set rent_type=?, deposit=800000, rent_price=70000 where room_id=?", type, room);
        return room;
    }

    private AbstractMockHttpServletRequestBuilder<?> application(int room) {
        return application(room, "2042-01-01", "2042-02-01", "1");
    }

    private AbstractMockHttpServletRequestBuilder<?> application(int room, String start, String end, String day) {
        return multipart("/contracts")
                .file(new MockMultipartFile("signFile", "sign.png", "image/png", SIGNATURE))
                .header("Authorization", bearer(OWNER, "tenant"))
                .param("roomId", String.valueOf(room)).param("paymentDay", day)
                .param("contractStart", start).param("contractEnd", end)
                .param("lessorAddr", "Test").param("lessorNm", "Test").param("lessorRrn", SYNTHETIC_NUMBER)
                .param("lessorTel", "000").param("rentPrice", "0").param("deposit", "0");
    }

    @Test
    void publicPropertyDetailsOmitTheIdentifierAndAdminJsonKeepsItsExistingShape() throws Exception {
        int room = jdbc.queryForObject("select room_id from rooms where delete_yn='N' order by room_id limit 1", Integer.class);
        int building = jdbc.queryForObject("select building_id from rooms where room_id=?", Integer.class, room);
        jdbc.update("update building set building_lessor_rrn=? where building_id=?", SYNTHETIC_NUMBER, building);

        for (String path : List.of("/buildings/" + building, "/rooms/" + room)) {
            mvc.perform(get(path)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.buildingLessorRrn").doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.data.buildingId").value(building));
            mvc.perform(get("/admin" + path).header("Authorization", bearer(OWNER, "tenant")))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/admin" + path).header("Authorization", bearer(ADMIN, "admin")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.buildingLessorRrn").value(SYNTHETIC_NUMBER))
                    .andExpect(jsonPath("$.data.buildingId").value(building))
                    .andExpect(jsonPath("$.data.detail").doesNotHaveJsonPath());
        }
    }

    @Test
    void checksContractOwnershipForListsMetadataAndExistingContentLinks() throws Exception {
        var attached = attachDocuments();
        var document = attached.getFiles().getFirst();
        var signature = attached.getFiles().getLast();
        String owner = bearer(OWNER, "tenant");
        String admin = bearer(ADMIN, "admin");
        String other = bearer(OTHER, "tenant");
        String guest = bearer("guest", "guest");
        String metadata = "/files/" + document.getFileId();

        for (String path : List.of(metadata, document.getViewUrl(), document.getDownloadUrl(), signature.getViewUrl())) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", other)).andExpect(status().isForbidden());
            mvc.perform(get(path).header("Authorization", guest)).andExpect(status().isForbidden());
        }
        for (String principal : List.of(owner, admin)) {
            mvc.perform(withContract(get("/files")).header("Authorization", principal))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                    .andExpect(jsonPath("$.data[0].filePath").doesNotExist());
            mvc.perform(get(metadata).header("Authorization", principal)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.renameFilename").doesNotExist());
            mvc.perform(get(document.getDownloadUrl()).header("Authorization", principal))
                    .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT))
                    .andExpect(header().string("Cache-Control", "no-store"));
            mvc.perform(get(signature.getViewUrl()).header("Authorization", principal))
                    .andExpect(status().isOk()).andExpect(content().bytes(SIGNATURE));
        }
        mvc.perform(withContract(get("/files"))).andExpect(status().isUnauthorized());
        for (String principal : List.of(other, guest)) {
            mvc.perform(withContract(get("/files")).header("Authorization", principal))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", owner))
                .andExpect(status().isForbidden());
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        mvc.perform(get("/contracts/me").header("Authorization", owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].contractId").value(CONTRACT_ID))
                .andExpect(jsonPath("$.data[0].contractPdfUrl").value(document.getDownloadUrl()));

        var stored = files.getFile(signature.getFileId());
        String staticPath = "/static-files/" + stored.getFilePath() + "/" + stored.getRenameFilename();
        mvc.perform(get(staticPath).header("Authorization", owner)).andExpect(status().isForbidden());

        jdbc.update("update users set user_role='tenant' where user_id=?", ADMIN);
        entityManager.clear();
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", admin))
                .andExpect(status().isForbidden());
        mvc.perform(get(document.getDownloadUrl()).header("Authorization", admin))
                .andExpect(status().isForbidden());
    }

    @Test
    void detachedDocumentsDisappearFromListsAndExistingLinksEvenForAdministrators() throws Exception {
        var attached = attachDocuments();
        var old = attached.getFiles().getFirst();
        var signature = attached.getFiles().getLast();
        jdbc.update("update contract set contract_pdf_file_id=null where contract_id=?", CONTRACT_ID);
        entityManager.clear();
        String admin = bearer(ADMIN, "admin");
        for (String actor : List.of(bearer(OWNER, "tenant"), admin)) {
            mvc.perform(withContract(get("/files")).header("Authorization", actor))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].fileId").value(signature.getFileId()));
            for (String path : List.of("/files/" + old.getFileId(), old.getViewUrl(), old.getDownloadUrl())) {
                mvc.perform(get(path).header("Authorization", actor)).andExpect(status().isNotFound());
            }
        }
        mvc.perform(get(old.getAdminDownloadUrl()).header("Authorization", admin)).andExpect(status().isNotFound());
    }

    @Test
    void administratorsCanReviewBothKindsOfMismatchBeforePaginationWithoutChangingTheLease() throws Exception {
        var document = attachDocuments().getFiles().getFirst();
        int firstRoom = jdbc.queryForObject("select room_id from contract where contract_id=?", Integer.class, CONTRACT_ID);
        int otherRoom = jdbc.queryForObject("select min(room_id) from rooms where room_id<>?", Integer.class, firstRoom);
        jdbc.update("update rooms set rent_type='stay' where room_id=?", firstRoom);
        jdbc.update("update rooms set rent_type='monthly_rent' where room_id=?", otherRoom);
        jdbc.update("""
            insert into contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price,
                                  payment_day, lessor_nm, lessor_tel, lessor_addr, lessor_rrn, rent_type, contract_st)
            values (98042, ?, ?, '2040-07-01', '2040-07-31', 500, 1, 'Test', '000', 'Test', ?, 'stay', 'approved'),
                   (98043, ?, ?, '2040-08-01', '2040-08-31', 600, 1, 'Test', '000', 'Test', ?, 'monthly_rent', 'approved')
            """, OWNER, otherRoom, SYNTHETIC_NUMBER, OWNER, otherRoom, SYNTHETIC_NUMBER);
        jdbc.update("""
            insert into monthly_charge (contract_id, charge_type, billing_dt, price, charge_st)
            values (?, 'rent', '2040-02', 410, 'paid')
            """, CONTRACT_ID);
        entityManager.clear();
        String admin = bearer(ADMIN, "admin");
        String owner = bearer(OWNER, "tenant");
        String filter = "/admin/contracts?keyword=" + OWNER + "&rentTypeMismatchOnly=true&size=1&direct=ASC";
        mvc.perform(get(filter)).andExpect(status().isUnauthorized());
        for (String token : List.of(owner, bearer(OTHER, "tenant"), bearer("guest", "guest"))) {
            mvc.perform(get(filter).header("Authorization", token)).andExpect(status().isForbidden());
        }
        mvc.perform(get(filter).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.content[0].contractId").value(CONTRACT_ID))
                .andExpect(jsonPath("$.data.content[0].rentType").value("monthly_rent"))
                .andExpect(jsonPath("$.data.content[0].currentRoomRentType").value("stay"))
                .andExpect(jsonPath("$.data.content[0].contractPdfFileId").value(document.getFileId()))
                .andExpect(jsonPath("$.data.content[0].lessorRrn").doesNotExist());
        mvc.perform(get(filter + "&page=2").header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].contractId").value(98042))
                .andExpect(jsonPath("$.data.content[0].rentType").value("stay"))
                .andExpect(jsonPath("$.data.content[0].currentRoomRentType").value("monthly_rent"));
        mvc.perform(get(filter + "&contractStatus=approved").header("Authorization", admin))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].contractId").value(98042));
        mvc.perform(get(filter + "&contractId=98043").header("Authorization", admin))
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get("/admin/contracts").param("contractId", "98043").header("Authorization", admin))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].contractId").value(98043));
        mvc.perform(get("/admin/contracts").param("keyword", OWNER).header("Authorization", admin))
                .andExpect(jsonPath("$.data.totalElements").value(3));
        mvc.perform(get("/admin/contracts/" + CONTRACT_ID).header("Authorization", admin))
                .andExpect(jsonPath("$.data.rentType").value("monthly_rent"))
                .andExpect(jsonPath("$.data.currentRoomRentType").value("stay"));
        mvc.perform(get("/contracts/me").header("Authorization", owner))
                .andExpect(jsonPath("$.data[*].currentRoomRentType").doesNotExist());
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        assertThat(jdbc.queryForObject("select rent_type from contract where contract_id=?", String.class, CONTRACT_ID))
                .isEqualTo("monthly_rent");
        assertThat(jdbc.queryForList("select price from monthly_charge where contract_id=? and charge_st='paid'",
                Integer.class, CONTRACT_ID)).containsExactly(410);
    }

    @Test
    void aStatusEditCannotCopyTheCurrentRoomTypeIntoTheContract() throws Exception {
        attachDocuments();
        jdbc.update("""
            update rooms r join contract c on r.room_id=c.room_id
            set r.rent_type='stay' where c.contract_id=?
            """, CONTRACT_ID);
        entityManager.clear();
        mvc.perform(multipart(HttpMethod.PUT, "/admin/contracts/" + CONTRACT_ID)
                        .param("contractStatus", "approved")
                        .param("rentType", "stay")
                        .header("Authorization", bearer(ADMIN, "admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.contractStatus").value("approved"))
                .andExpect(jsonPath("$.data.rentType").value("monthly_rent"))
                .andExpect(jsonPath("$.data.currentRoomRentType").value("stay"));
        entityManager.flush();
        assertThat(jdbc.queryForObject("select rent_type from contract where contract_id=?", String.class, CONTRACT_ID))
                .isEqualTo("monthly_rent");
    }

    @Test
    void contractAndPropertyAdministrationRequireBothAnAdminTokenAndACurrentAdminAccount() throws Exception {
        var document = attachDocuments().getFiles().getFirst();
        String admin = bearer(ADMIN, "admin");
        String owner = bearer(OWNER, "tenant");
        String detail = "/admin/contracts/" + CONTRACT_ID;
        int room = jdbc.queryForObject("SELECT room_id FROM contract WHERE contract_id=?", Integer.class, CONTRACT_ID);
        int building = jdbc.queryForObject("SELECT building_id FROM rooms WHERE room_id=?", Integer.class, room);
        var routes = List.of("/admin/contracts", detail, "/admin/residents", "/admin/buildings/" + building,
                "/admin/rooms/" + room, "/admin/spaces", "/admin/property/dashboard?buildingId=" + building);

        mvc.perform(get(detail).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contractPdfFileId").value(document.getFileId()));
        jdbc.update("UPDATE users SET user_role='tenant' WHERE user_id=?", ADMIN);
        entityManager.clear();
        for (String route : routes) {
            mvc.perform(get(route)).andExpect(status().isUnauthorized());
            mvc.perform(get(route).header("Authorization", admin)).andExpect(status().isForbidden());
            mvc.perform(get(route).header("Authorization", owner)).andExpect(status().isForbidden());
        }
        mvc.perform(multipart(HttpMethod.PUT, detail).param("contractStatus", "cancelled")
                        .header("Authorization", admin))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/residents").contentType("application/json").content("{}")
                        .header("Authorization", admin))
                .andExpect(status().isForbidden());
        mvc.perform(get(document.getDownloadUrl()).header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));

        // An older, lower-privilege token must not gain the new role from a database promotion.
        String prior = bearer(ADMIN, "tenant");
        jdbc.update("UPDATE users SET user_role='admin' WHERE user_id=?", ADMIN);
        entityManager.clear();
        for (String route : List.of(detail, document.getDownloadUrl(), document.getAdminDownloadUrl())) {
            mvc.perform(get(route).header("Authorization", prior)).andExpect(status().isForbidden());
        }
        String body = "[" + document.getFileId() + "]";
        mvc.perform(delete("/files/admin").contentType("application/json").content(body)
                .header("Authorization", prior)).andExpect(status().isForbidden());
        mvc.perform(withContract(delete("/files")).contentType("application/json").content(body)
                .header("Authorization", prior)).andExpect(status().isForbidden());
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        mvc.perform(get(detail).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contractStatus").value("requested"));
    }

    @Test
    void contractsStayWithTheirOwnersAcrossBuildingsAndCannotBeReadWithGuestCredentials() throws Exception {
        var original = attachDocuments().getFiles().getFirst();
        int otherContract = CONTRACT_ID + 1;
        int ownerBuilding = jdbc.queryForObject("""
                SELECT r.building_id FROM contract c JOIN rooms r ON c.room_id = r.room_id
                WHERE c.contract_id = ?
                """, Integer.class, CONTRACT_ID);
        int inserted = jdbc.update("""
                INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price,
                        payment_day, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
                SELECT ?, ?, r.room_id, '2040-01-01', '2040-06-01', 340, 8, 'Other', '000', 'Other', ?
                FROM rooms r WHERE r.building_id <> ? ORDER BY r.room_id LIMIT 1
                """, otherContract, OTHER, SYNTHETIC_NUMBER, ownerBuilding);
        assertThat(inserted).isOne();
        var second = files.uploadFiles(FileUploadRequest.builder().fileParentType("CONTRACT").fileParentId(otherContract)
                .files(List.of(fixture("other.pdf", "application/pdf", DOCUMENT))).build()).getFiles().getFirst();
        jdbc.update("update contract set contract_pdf_file_id=? where contract_id=?", second.getFileId(), otherContract);
        String owner = bearer(OWNER, "tenant");
        String other = bearer(OTHER, "tenant");
        mvc.perform(get("/contracts/me").header("Authorization", owner).param("userId", OTHER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].contractId").value(CONTRACT_ID));
        mvc.perform(get("/contracts/me").header("Authorization", other).param("userId", OWNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].contractId").value(otherContract));
        mvc.perform(get(original.getDownloadUrl()).header("Authorization", other)).andExpect(status().isForbidden());
        mvc.perform(get(second.getDownloadUrl()).header("Authorization", owner)).andExpect(status().isForbidden());
        mvc.perform(get(second.getDownloadUrl()).header("Authorization", other))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        for (String path : List.of(original.getDownloadUrl(), second.getDownloadUrl())) {
            mvc.perform(get(path).header("Authorization", bearer(ADMIN, "admin")))
                    .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        }
        String guest = bearer(OWNER, "guest");
        mvc.perform(get("/contracts/me").header("Authorization", guest)).andExpect(status().isForbidden());
        mvc.perform(multipart("/contracts").header("Authorization", guest)).andExpect(status().isForbidden());
        mvc.perform(get(original.getDownloadUrl()).header("Authorization", guest)).andExpect(status().isForbidden());
    }

    @Test
    void contractAnalysisSendsOnlyTheAuthenticatedAccountsStatusAndTimeHistory() throws Exception {
        attachDocuments();
        jdbc.update("UPDATE contract SET created_at='2020-03-03 12:30:00' WHERE contract_id=?", CONTRACT_ID);
        entityManager.clear();
        String request = """
                {"userId":"contract-fixture-other","contractCount":99,"contractSt":"active",
                 "createdAt":"2030-05-01T00:00:00","patternScore":1.0}
                """;
        mvc.perform(post("/ai/contract/anomaly").header("Authorization", bearer("guest", "guest"))
                        .contentType("application/json").content(request)).andExpect(status().isForbidden());
        verifyNoInteractions(gateway);
        when(gateway.execute(any())).thenReturn(AiGatewayResponse.builder().answer("ok").build());
        mvc.perform(post("/ai/contract/anomaly").header("Authorization", bearer(OWNER, "tenant"))
                        .contentType("application/json").content(request)).andExpect(status().isOk());
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        assertThat(sent.getValue().getUserId()).isEqualTo(OWNER);
        assertThat(sent.getValue().getSlots())
                .containsOnlyKeys("contractCount", "contractSt", "createdAt", "items", "patternScore")
                .containsEntry("contractCount", 1)
                .containsEntry("contractSt", "requested")
                .containsEntry("createdAt", "2020-03-03T12:30")
                .containsEntry("patternScore", 0.32)
                .containsEntry("items", List.of(java.util.Map.of(
                        "contract_st", "requested", "created_at", "2020-03-03T12:30")));
    }

    @Test
    void genericUploadAndDeleteRoutesCannotModifyContractFilesWithoutPermission() throws Exception {
        var document = attachDocuments().getFiles().getFirst();
        String owner = bearer(OWNER, "tenant");
        String other = bearer(OTHER, "tenant");
        String guest = bearer("guest", "guest");
        String admin = bearer(ADMIN, "admin");
        String body = "[" + document.getFileId() + "]";

        for (String principal : List.of(owner, other, guest)) {
            mvc.perform(withContract(delete("/files")).header("Authorization", principal)
                            .contentType("application/json").content(body))
                    .andExpect(status().isForbidden());
            mvc.perform(delete("/files/admin").header("Authorization", principal)
                            .contentType("application/json").content(body))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(withContract(delete("/files")).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(withContract(multipart("/files").file(fixture("unrelated.pdf", "application/pdf", DOCUMENT))))
                .andExpect(status().isForbidden());
        mvc.perform(get(document.getDownloadUrl()).header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(content().bytes(DOCUMENT));
        mvc.perform(delete("/files/admin").header("Authorization", admin).contentType("application/json").content(body))
                .andExpect(status().isOk());
        mvc.perform(get(document.getDownloadUrl()).header("Authorization", owner)).andExpect(status().isNotFound());
        mvc.perform(get(document.getAdminDownloadUrl()).header("Authorization", admin)).andExpect(status().isNotFound());
    }

    @Test
    void ordinaryRoomPhotosRemainPublic() throws Exception {
        var photo = files.uploadFiles(FileUploadRequest.builder().fileParentType("ROOM").fileParentId(1)
                .files(List.of(fixture("room.png", "image/png", SIGNATURE))).build()).getFiles().getFirst();
        mvc.perform(get(photo.getViewUrl())).andExpect(status().isOk()).andExpect(content().bytes(SIGNATURE));
    }

    @Test
    void contractMetadataNeverResolvesAStorageOriginUrl() {
        var storage = mock(StorageService.class);
        var metadata = FileResponse.fromEntity(UploadFile.builder()
                .fileId(43).fileParentType("CONTRACT").fileParentId(CONTRACT_ID)
                .filePath("CONTRACT/fixture").renameFilename("fixture.pdf").build(), storage);
        assertThat(metadata.getViewUrl()).isEqualTo("/files/43/view");
        assertThat(metadata.getAdminDownloadUrl()).isEqualTo("/files/admin/43/download");
        verifyNoInteractions(storage);
    }

    private FileUploadResponse attachDocuments() {
        jdbc.update("""
            insert into contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                                  lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
            select ?, ?, room_id, '2040-01-01', '2040-06-01', 300, 5, 'Fixture', '000', 'Fixture', ?
            from rooms order by room_id limit 1
            """, CONTRACT_ID, OWNER, SYNTHETIC_NUMBER);
        var response = files.uploadFiles(FileUploadRequest.builder().fileParentType("CONTRACT").fileParentId(CONTRACT_ID)
                .files(List.of(fixture("lease.pdf", "application/pdf", DOCUMENT), fixture("signature.png", "image/png", SIGNATURE)))
                .build());
        jdbc.update("update contract set contract_pdf_file_id=?, lessor_sign_file_id=? where contract_id=?",
                response.getFiles().getFirst().getFileId(), response.getFiles().getLast().getFileId(), CONTRACT_ID);
        return response;
    }

    private MockMultipartFile fixture(String filename, String type, byte[] bytes) {
        return new MockMultipartFile("files", filename, type, bytes);
    }

    private <T extends AbstractMockHttpServletRequestBuilder<T>> T withContract(T request) {
        return request.param("fileParentType", "contract").param("fileParentId", String.valueOf(CONTRACT_ID));
    }

    private String bearer(String user, String role) {
        return "Bearer " + jwt.createAccessToken(user, role);
    }
}
