package org.myweb.uniplace.domain.file.api;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.api.dto.response.FileUploadResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.file.domain.entity.UploadFile;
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
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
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
