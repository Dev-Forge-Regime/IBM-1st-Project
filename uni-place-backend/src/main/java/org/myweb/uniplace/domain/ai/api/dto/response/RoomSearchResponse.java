package org.myweb.uniplace.domain.ai.api.dto.response;

import lombok.Builder;
import lombok.Getter;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;

@Getter
@Builder
public class RoomSearchResponse {

    private String message;
    private Double confidence;
    private Object recommendations;
    private Object rentalCostsSource;

    public static RoomSearchResponse from(AiGatewayResponse response) {
        if (response == null) {
            return RoomSearchResponse.builder().build();
        }
        var metadata = response.getMetadata();
        return RoomSearchResponse.builder()
            .message(response.getAnswer())
            .confidence(response.getConfidence())
            .recommendations(metadata != null ? metadata.get("recommendations") : null)
            .rentalCostsSource(metadata != null ? metadata.get("rental_costs_source") : null)
            .build();
    }
}
