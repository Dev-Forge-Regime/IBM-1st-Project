package org.myweb.uniplace.domain.ai.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.community.repository.BoardRepository;
import org.myweb.uniplace.domain.support.repository.FaqRepository;
import org.myweb.uniplace.domain.support.repository.NoticeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * The notice search is a native query with its own ORDER BY, so the chatbot's notice lookups must not add a Sort
 * named after an entity property (it would reach MySQL as {@code order by n.updatedAt}). Runs both lookups against
 * the real schema. Skipped where Docker is not available.
 */
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class NoticeContextMySqlTest {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final String AUTHOR = "notice-context-author";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private NoticeRepository notices;
    @Autowired private FaqRepository faqs;
    @Autowired private BoardRepository boards;
    @MockitoBean private AiGateway gateway;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void addNotices() {
        jdbc.update("""
            INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role)
            VALUES (?, 'Author', 'notice-context@example.invalid', 'fixture', '2000-01-01', '01000000993', 'admin')
            """, AUTHOR);
        for (int i = 1; i <= 10; i++) {
            jdbc.update("""
                INSERT INTO notice (notice_title, user_id, notice_ctnt, importance, code)
                SELECT ?, ?, 'synthetic', ?, code FROM common_code LIMIT 1
                """, "zzcontext notice " + i, AUTHOR, i == 3 ? "Y" : "N");
        }
    }

    @Test
    void generalQuestionsReadNoticesInTheQuerysOwnOrder() {
        new GeneralQaUseCase(gateway, faqs, notices).execute(request("zzcontext"));

        assertThat(sentItems()).extracting(item -> item.get("title")).containsExactly(
            "zzcontext notice 3", "zzcontext notice 10", "zzcontext notice 9", "zzcontext notice 8",
            "zzcontext notice 7", "zzcontext notice 6", "zzcontext notice 5", "zzcontext notice 4");
    }

    @Test
    void communityQuestionsReadNoticesInTheQuerysOwnOrder() {
        new CommunityContentUseCase(gateway, boards, notices, faqs)
            .execute(request("zzcontext", Map.of("topic", "notice")));

        assertThat(sentItems()).extracting(item -> item.get("title")).containsExactly(
            "zzcontext notice 3", "zzcontext notice 10", "zzcontext notice 9", "zzcontext notice 8",
            "zzcontext notice 7", "zzcontext notice 6", "zzcontext notice 5", "zzcontext notice 4");
    }

    private static AiGatewayRequest request(String prompt) {
        return request(prompt, Map.of());
    }

    private static AiGatewayRequest request(String prompt, Map<String, Object> slots) {
        return AiGatewayRequest.builder().prompt(prompt).slots(slots).build();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> sentItems() {
        var sent = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(sent.capture());
        return ((List<Map<String, Object>>) sent.getValue().getSlots().get("items")).stream()
            .filter(item -> "NOTICE".equals(item.get("source_type"))).toList();
    }
}
