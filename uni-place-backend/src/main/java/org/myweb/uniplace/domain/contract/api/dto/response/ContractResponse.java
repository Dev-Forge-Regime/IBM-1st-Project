package org.myweb.uniplace.domain.contract.api.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;

import lombok.*;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ContractResponse {

    private Integer contractId;
    private Integer roomId;
    private Integer roomNo;
    private Integer buildingId;
    private String buildingNm;
    private String buildingAddr;
    private boolean buildingDeleted;
    private LocalDate contractStart;
    private LocalDate contractEnd;
    private BigDecimal deposit;
    private BigDecimal rentPrice;
    private BigDecimal manageFee;
    private Integer paymentDay;
    private Contract.RentType rentType;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String currentRoomRentType;
    private ContractStatus contractStatus;
    private String lessorNm;
    private LocalDateTime requestedAt;
    private LocalDateTime approvedAt;
    private LocalDateTime moveinAt;
    private Integer contractPdfFileId;
    private String contractPdfUrl;

    public static ContractResponse forAdmin(Contract c) {
        ContractResponse response = fromEntity(c);
        Room room = c.getRoom();
        if (room != null && room.getRentType() != null) {
            response.currentRoomRentType = room.getRentType().name();
        }
        return response;
    }

    public static ContractResponse fromEntity(Contract c) {
        Room r = c.getRoom();
        Building b = (r != null ? r.getBuilding() : null);

        Integer pdfId = c.getContractPdfFileId();
        String pdfUrl = pdfId == null ? null : "/files/" + pdfId + "/download";

        return ContractResponse.builder()
                .contractId(c.getContractId())
                .roomId(r != null ? r.getRoomId() : null)
                .roomNo(r != null ? r.getRoomNo() : null)
                .buildingId(b != null ? b.getBuildingId() : null)
                .buildingNm(b != null ? b.getBuildingNm() : null)
                .buildingAddr(b != null ? b.getBuildingAddr() : null)
                .buildingDeleted(b != null && b.isDeleted())
                .contractStart(c.getContractStart())
                .contractEnd(c.getContractEnd())
                .deposit(c.getDeposit())
                .rentPrice(c.getRentPrice())
                .manageFee(c.getManageFee())
                .paymentDay(c.getPaymentDay())
                .rentType(c.getRentType())
                .contractStatus(c.getContractSt())
                .lessorNm(c.getLessorNm())
                .requestedAt(c.getCreatedAt())
                .approvedAt(c.getSignAt())
                .moveinAt(c.getMoveinAt())
                .contractPdfFileId(pdfId)
                .contractPdfUrl(pdfUrl)
                .build();
    }
}
