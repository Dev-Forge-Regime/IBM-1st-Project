package org.myweb.uniplace.domain.property.api.dto.response;

import java.math.BigDecimal;

public record RentalCosts(String currency, String unit, BigDecimal rent,
        BigDecimal managementFee, BigDecimal refundableDeposit) {

    public static RentalCosts inWon(BigDecimal rent, BigDecimal managementFee, BigDecimal deposit) {
        return new RentalCosts("KRW", "major", rent, managementFee, deposit);
    }
}
