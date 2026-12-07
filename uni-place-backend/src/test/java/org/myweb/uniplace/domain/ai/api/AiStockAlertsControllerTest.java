package org.myweb.uniplace.domain.ai.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AiStockAlertsControllerTest {
    @Test
    void returnsTheAlertAndKeepsTheNoAlertResponseOnUpstreamFailure() {
        var builder = RestClient.builder().baseUrl("http://ai.invalid");
        var upstream = MockRestServiceServer.bindTo(builder).build();
        String path = "http://ai.invalid/api/v1/ai/admin/stock-alerts";
        upstream.expect(requestTo(path)).andExpect(header("X-Internal-Token", "synthetic-alert-token"))
            .andRespond(withSuccess("{\"alert\":\"fixture message\"}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(path)).andRespond(withStatus(HttpStatus.NO_CONTENT));
        upstream.expect(requestTo(path)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var controller = new AiController(null, null, null, builder.build());
        ReflectionTestUtils.setField(controller, "internalToken", "synthetic-alert-token");

        assertThat(controller.adminStockAlerts().getData()).containsEntry("alert", "fixture message");
        assertThat(controller.adminStockAlerts().getData()).containsEntry("alert", null);
        assertThat(controller.adminStockAlerts().getData()).containsEntry("alert", null);
        upstream.verify();
    }
}
