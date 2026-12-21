package org.myweb.uniplace.domain.ai.application.gateway;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.domain.enums.UserStatus;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.http.HttpStatus.NOT_FOUND;

class AiActorGatewayTest {
    private final String account = "합성-계정";
    private final String token = "synthetic-internal-actor-token";
    private final UserRepository users = mock(UserRepository.class);
    private final AiGatewayProperties properties = new AiGatewayProperties();
    private final MockRestServiceServer server;
    private final AiGateway gateway;

    AiActorGatewayTest() {
        properties.setBaseUrl("http://ai.invalid");
        var builder = RestClient.builder().baseUrl(properties.getBaseUrl());
        server = MockRestServiceServer.bindTo(builder).build();
        var client = builder.build();
        gateway = new AiGatewayImpl(client, client, properties, users, token);
    }

    @Test
    void forwardsTheCurrentAccountToChatWithoutElevatingItsPolicyAudience() {
        when(users.findById(account)).thenReturn(Optional.of(User.builder().userId(account)
            .userRole(UserRole.user).userSt(UserStatus.active).build()));
        server.expect(requestTo(properties.getBaseUrl() + properties.getAiAgentChatbotPath()))
            .andExpect(header("X-Internal-Token", token))
            .andExpect(header("X-AI-Actor",
                Base64.getUrlEncoder().encodeToString(account.getBytes(StandardCharsets.UTF_8))))
            .andExpect(headerDoesNotExist("X-Policy-Role"))
            .andRespond(withSuccess("{\"answer\":\"fixture\"}", MediaType.APPLICATION_JSON));

        assertThat(forward(AiIntent.AI_AGENT_CHATBOT, account, "user", account)).isEqualTo("fixture");
        server.verify();
    }

    @Test
    void guestsMismatchedSubjectsAndInactiveAccountsGetOnlyPublicChat() {
        when(users.findById(account)).thenReturn(Optional.of(User.builder().userId(account)
            .userRole(UserRole.tenant).userSt(UserStatus.inactive).build()));
        for (String[] subject : new String[][] {
                {"GUEST_fixture", "guest", "GUEST_fixture"}, {account, "tenant", "another-account"},
                {account, "tenant", account},
        }) {
            server.expect(requestTo(properties.getBaseUrl() + properties.getAiAgentChatbotPath()))
                .andExpect(headerDoesNotExist("X-Internal-Token"))
                .andExpect(headerDoesNotExist("X-AI-Actor"))
                .andRespond(withSuccess("{\"answer\":\"public\"}", MediaType.APPLICATION_JSON));
            assertThat(forward(AiIntent.AI_AGENT_CHATBOT, subject[0], subject[1], subject[2])).isEqualTo("public");
            server.verify();
            server.reset();
        }
    }

    @Test
    void preservesPolicyAudienceWithoutAttachingAnActor() {
        when(users.findById(account)).thenReturn(Optional.of(User.builder().userId(account)
            .userRole(UserRole.tenant).userSt(UserStatus.active).build()));
        server.expect(requestTo(properties.getBaseUrl() + properties.getAiAgentRagSearchPath()))
            .andExpect(header("X-Internal-Token", token))
            .andExpect(header("X-Policy-Role", "tenant"))
            .andExpect(headerDoesNotExist("X-AI-Actor"))
            .andRespond(withSuccess("{\"answer\":\"fixture\"}", MediaType.APPLICATION_JSON));

        assertThat(forward(AiIntent.AI_AGENT_RAG_SEARCH, account, "tenant", account)).isEqualTo("fixture");
        server.verify();
    }

    @Test
    void structuredStatusCallsDoNotResolveOrForwardAnActor() {
        server.expect(requestTo(properties.getBaseUrl() + properties.getPaymentStatusSummaryPath()))
            .andExpect(headerDoesNotExist("X-Internal-Token"))
            .andExpect(headerDoesNotExist("X-AI-Actor"))
            .andRespond(withSuccess("{\"answer\":\"fixture\"}", MediaType.APPLICATION_JSON));

        assertThat(forward(AiIntent.PAYMENT_STATUS_SUMMARY, account, "tenant", account)).isEqualTo("fixture");
        verifyNoInteractions(users);
        server.verify();
    }

    @Test
    void monthlyStatementsRequireTheSameOwnerAndFailClosedOnOlderServices() {
        var intent = AiIntent.PAYMENT_MONTHLY_STATEMENT;
        assertThatThrownBy(() -> forward(intent, account, "tenant", "another"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verifyNoInteractions(users);
        when(users.findById(account)).thenReturn(Optional.of(User.builder().userId(account)
            .userRole(UserRole.tenant).userSt(UserStatus.active).build()));
        server.expect(requestTo(properties.getBaseUrl() + "/api/v1/ai/payments/monthly-statements"))
            .andExpect(header("X-Internal-Token", token))
            .andExpect(header("X-Document-Owner",
                Base64.getUrlEncoder().encodeToString(account.getBytes(StandardCharsets.UTF_8))))
            .andExpect(headerDoesNotExist("X-Order-Owner"))
            .andRespond(withStatus(NOT_FOUND));
        assertThatThrownBy(() -> forward(intent, account, "tenant", account))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AI_DOCUMENT_UNAVAILABLE));
        server.verify();
    }

    private String forward(AiIntent intent, String principalId, String role, String bodyId) {
        var principal = new AuthUser(principalId, role);
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        try {
            return gateway.execute(AiGatewayRequest.builder().intent(intent)
                .userId(bodyId).prompt("합성 조회").build()).getAnswer();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
