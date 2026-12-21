package org.myweb.uniplace.domain.billing.api.dto.response;

import lombok.Getter;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;

import java.time.LocalDateTime;

@Getter
public class MonthlyChargeDetailResponse extends MonthlyChargeResponse {
    private LocalDateTime createdAt;

    public MonthlyChargeDetailResponse(MonthlyCharge monthlyCharge, Integer paymentDay) {
        super(monthlyCharge, paymentDay);
        this.createdAt = monthlyCharge.getCreatedAt();
    }
}
