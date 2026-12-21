package org.myweb.uniplace.domain.inspection.domain.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.inspection.domain.enums.IssueSeverity;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class InspectionAiClient {
    private static final String ENDPOINT = "/api/v1/ai/inspections/image-compare";
    private final RestClient aiRestClient;

    public InspectionAiClient(@Qualifier("aiInspectionRestClient") RestClient aiRestClient) {
        this.aiRestClient = aiRestClient;
    }

    public InspectionAiResult compare(String beforeImageB64, String afterImageB64,
                                      String spaceType, Integer spaceId) {
        Map<String, Object> body = new HashMap<>();
        body.put("before_image_b64", beforeImageB64);
        body.put("after_image_b64", afterImageB64);
        body.put("space_type", spaceType);
        body.put("space_id", spaceId);

        InspectionAiResult result;
        try {
            result = aiRestClient.post()
                    .uri(ENDPOINT)
                    .body(body)
                    .retrieve()
                    .body(InspectionAiResult.class);
        } catch (RestClientResponseException failure) {
            int status = failure.getStatusCode().value();
            if (status == 400 || status == 413 || status == 422) {
                throw new BusinessException(imageError(failure, status));
            }
            log.warn("Inspection analysis rejected by AI status={}", status);
            throw new BusinessException(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE);
        } catch (RestClientException | IllegalArgumentException failure) {
            log.warn("Inspection analysis failed type={}", failure.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE);
        }
        if (result == null || !result.isValid(beforeImageB64 == null)) {
            log.warn("Inspection analysis returned an invalid result");
            throw new BusinessException(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE);
        }
        return result;
    }

    private ErrorCode imageError(RestClientResponseException failure, int status) {
        try {
            JsonNode response = failure.getResponseBodyAs(JsonNode.class);
            if (response != null && response.path("detail").path("code").asText().startsWith("INSPECTION_BEFORE_")) {
                return ErrorCode.INSPECTION_INVALID_BASELINE;
            }
        } catch (RuntimeException ignored) {
            // Older FastAPI versions send a string detail. Use the HTTP status.
        }
        return status == 413 ? ErrorCode.INSPECTION_IMAGE_TOO_LARGE : ErrorCode.INSPECTION_INVALID_IMAGE;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DetectedIssueDto(
            @JsonProperty("issue_type") String issueType,
            IssueSeverity severity,
            String description
    ) {
        boolean isValid() {
            return issueType != null && !issueType.isBlank() && issueType.length() <= 50 && severity != null
                    && (description == null || description.length() <= 1000);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InspectionAiResult(
            @JsonProperty("change_percent") Double changePercent,
            @JsonProperty("has_significant_change") Boolean hasSignificantChange,
            @JsonProperty("is_first_inspection") Boolean isFirstInspection,
            @JsonProperty("diff_image_b64") String diffImageB64,
            @JsonProperty("ai_summary") String aiSummary,
            @JsonProperty("detected_issues") List<DetectedIssueDto> detectedIssues
    ) {
        boolean isValid(boolean expectsFirst) {
            if (changePercent == null || !Double.isFinite(changePercent) || changePercent < 0 || changePercent > 100
                    || hasSignificantChange == null || isFirstInspection == null || isFirstInspection != expectsFirst
                    || detectedIssues == null || aiSummary == null || aiSummary.length() > 1000) {
                return false;
            }
            if ((expectsFirst && hasSignificantChange) || (!hasSignificantChange && !detectedIssues.isEmpty())) {
                return false;
            }
            // Older model adapters encoded failures as successful responses with a summary.
            return !aiSummary.startsWith("Gemini API 키가 설정되지 않아")
                    && !aiSummary.startsWith("AI 응답 파싱에 실패했습니다")
                    && !aiSummary.startsWith("API 요청 한도")
                    && !aiSummary.startsWith("AI 분석 중 ")
                    && detectedIssues.stream().allMatch(issue -> issue != null && issue.isValid());
        }
    }
}
