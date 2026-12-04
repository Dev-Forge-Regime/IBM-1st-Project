package org.myweb.uniplace.domain.ai.api.dto.request;

import java.math.BigDecimal;

import lombok.Getter;
import org.myweb.uniplace.domain.ai.domain.AiIntent;

@Getter
public class RoomSearchRequest {

    private String userId;
    private String checkInDate;
    private String checkOutDate;
    private String buildingNm;
    private String buildingAddr;
    private String roomType;
    private BigDecimal rentPrice;
    private BigDecimal minRentPrice;
    private BigDecimal maxRentPrice;
    private Integer roomCapacity;
    private Integer minParkingCapacity;
    private BigDecimal minRoomSize;
    private BigDecimal maxRoomSize;
    private Integer floor;
    private String petAllowedYn;
    private String option;

    public AiIntent getIntent() {
        return AiIntent.ROOM_AVAILABILITY_SEARCH;
    }
}
