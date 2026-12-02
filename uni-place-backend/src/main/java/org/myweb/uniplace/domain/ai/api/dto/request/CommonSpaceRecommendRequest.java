package org.myweb.uniplace.domain.ai.api.dto.request;

import jakarta.validation.constraints.Positive;
import lombok.Getter;
import org.myweb.uniplace.domain.ai.domain.AiIntent;

@Getter
public class CommonSpaceRecommendRequest {

    private String userId;
    private Integer spaceId;
    private Integer buildingId;
    private String date;
    @Positive
    private Integer srNoPeople;
    private String srStartAt;
    private String srEndAt;
    private String usagePattern;

    public AiIntent getIntent() {
        return AiIntent.COMMON_SPACE_RECOMMEND;
    }
}
