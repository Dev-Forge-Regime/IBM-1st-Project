package org.myweb.uniplace.domain.ai.api.dto.request;

import java.math.BigDecimal;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import org.myweb.uniplace.domain.ai.domain.AiIntent;

@Getter
public class ContractRecommendRequest {

    private String userId;
    private String contractEnd;
    private Integer roomId;
    @Digits(integer = 12, fraction = 0)
    @PositiveOrZero
    private BigDecimal rentPrice;
    private Integer buildingId;

    public AiIntent getIntent() {
        return AiIntent.CONTRACT_RENEWAL_RECOMMEND;
    }
}
