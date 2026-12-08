package org.myweb.uniplace.domain.payment.application.gateway.kakao.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Getter;

@Getter
public class KakaoOrderResponse {

    @JsonProperty("tid")
    private String tid;

    @JsonProperty("status")
    private String status;

    @JsonProperty("partner_order_id")
    private String partnerOrderId;

    @JsonProperty("amount")
    private Amount amount;

    @JsonProperty("cancel_available_amount")
    private Amount cancelAvailableAmount;

    @JsonProperty("canceled_amount")
    private Amount canceledAmount;

    @JsonProperty("payment_action_details")
    private List<PaymentAction> paymentActions;

    @Getter
    public static class Amount {
        @JsonProperty("total")
        private Integer total;
    }

    @Getter
    public static class PaymentAction {
        @JsonProperty("aid")
        private String aid;

        @JsonProperty("amount")
        private Integer amount;

        @JsonProperty("payment_action_type")
        private String actionType;

        @JsonProperty("payload")
        private String payload;
    }
}
