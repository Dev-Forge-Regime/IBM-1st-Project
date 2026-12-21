package org.myweb.uniplace.domain.ai.api;

import org.junit.jupiter.api.Test;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AiStockAlertsControllerTest {
    private static final String PATH = "http://ai.invalid/api/v1/ai/admin/stock-alerts";
    private final AuthUser admin = new AuthUser("admin-fixture", "admin");
    private final CurrentAdministrator administrators = mock(CurrentAdministrator.class);
    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.invalid");
    private final MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
    private final AiController controller = new AiController(null, null, null, builder.build(), administrators);

    @Test
    void returnsTheAlertAndKeepsTheNoAlertResponseOnUpstreamFailure() {
        upstream.expect(requestTo(PATH)).andExpect(header("X-Internal-Token", "synthetic-alert-token"))
            .andRespond(withSuccess("{\"alert\":\"fixture message\",\"internal\":42}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(PATH)).andRespond(withStatus(HttpStatus.NO_CONTENT));
        upstream.expect(requestTo(PATH)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        upstream.expect(requestTo(PATH)).andRespond(withSuccess("{\"alert\":{}}", MediaType.APPLICATION_JSON));
        ReflectionTestUtils.setField(controller, "internalToken", "synthetic-alert-token");

        var result = controller.adminStockAlerts(admin);
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(result.getBody().getData()).containsOnlyKeys("alert").containsEntry("alert", "fixture message");
        for (int i = 0; i < 3; i++) {
            var empty = controller.adminStockAlerts(admin);
            assertThat(empty.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(empty.getBody().getData()).containsOnlyKeys("alert").containsEntry("alert", null);
        }
        upstream.verify();
    }

    @Test
    void missingInternalTokenSkipsTheRequest() {
        ReflectionTestUtils.setField(controller, "internalToken", " ");
        assertThat(controller.adminStockAlerts(admin).getBody().getData()).containsEntry("alert", null);
        upstream.verify();
    }

    @Test
    void discardsAlertWhenAccessIsRevokedDuringTheCall() {
        ReflectionTestUtils.setField(controller, "internalToken", "synthetic-alert-token");
        upstream.expect(requestTo(PATH)).andRespond(request -> {
            doThrow(new BusinessException(ErrorCode.FORBIDDEN)).when(administrators).require(admin);
            return withSuccess("{\"alert\":\"private\"}", MediaType.APPLICATION_JSON).createResponse(request);
        });
        assertThatThrownBy(() -> controller.adminStockAlerts(admin)).isInstanceOf(BusinessException.class);
        upstream.verify();
    }
}
