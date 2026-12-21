package org.myweb.uniplace.domain.payment.application.gateway.dto;

import java.math.BigDecimal;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class PaymentGatewayRefundResponse {

    private boolean success;
    private BigDecimal confirmedRefundPrice;
    private String refundResultJson;
}
