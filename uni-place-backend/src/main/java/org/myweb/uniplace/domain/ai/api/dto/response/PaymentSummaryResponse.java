package org.myweb.uniplace.domain.ai.api.dto.response;

import lombok.Builder;
import lombok.Getter;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;

@Getter
@Builder
public class PaymentSummaryResponse {

    private String summary;
    private Double confidence;
    private Object paymentAmounts;
    private Object paymentSource;
    private String downloadUrl;

    public static PaymentSummaryResponse from(AiGatewayResponse response) {
        if (response == null) {
            return PaymentSummaryResponse.builder().build();
        }
        var metadata = response.getMetadata();
        return PaymentSummaryResponse.builder()
            .summary(response.getAnswer())
            .confidence(response.getConfidence())
            .paymentAmounts(metadata != null ? metadata.get("payment_amounts") : null)
            .paymentSource(metadata != null ? metadata.get("payment_source") : null)
            .downloadUrl(metadata != null && metadata.get("download_url") instanceof String url ? url : null)
            .build();
    }
}
