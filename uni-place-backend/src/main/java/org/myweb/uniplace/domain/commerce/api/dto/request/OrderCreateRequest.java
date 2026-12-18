package org.myweb.uniplace.domain.commerce.api.dto.request;

import lombok.Getter;

import java.math.BigDecimal;
import java.util.List;

@Getter
public class OrderCreateRequest {

    private Integer buildingId;
    private Integer roomId;
    private String roomServiceDesc;
    private String idempotencyKey;
    private String expectedCartRevision;
    private BigDecimal expectedTotalPrice;
    private List<OrderItemDto> items;

    @Getter
    public static class OrderItemDto {
        private Integer prodId;
        private Integer orderQuantity;
    }
}
