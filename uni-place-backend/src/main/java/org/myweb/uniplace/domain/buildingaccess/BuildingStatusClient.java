package org.myweb.uniplace.domain.buildingaccess;

import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import static org.myweb.uniplace.domain.buildingaccess.BuildingAccess.*;

@Component
public class BuildingStatusClient {
    public static final String PATH = "/api/v1/ai/buildings/status-summary";
    private final RestClient client;
    private final String token;

    public BuildingStatusClient(@Qualifier("aiRecommendationRestClient") RestClient client,
                                @Value("${ai.internal.token:}") String token) {
        this.client = client;
        this.token = token.strip();
    }

    public Summary summarize(Counts counts) {
        if (token.isEmpty()) {
            throw new BusinessException(ErrorCode.BUILDING_SUMMARY_UNAVAILABLE);
        }
        try {
            Summary result = client.post().uri(PATH).header("X-Internal-Token", token)
                    .body(counts).retrieve().body(Summary.class);
            if (result != null && result.answer() != null && !result.answer().isBlank()) {
                return result;
            }
        } catch (RestClientException | IllegalArgumentException unavailable) {
            // Never expose internal headers, payloads or upstream errors to the reader.
        }
        throw new BusinessException(ErrorCode.BUILDING_SUMMARY_UNAVAILABLE);
    }
}
