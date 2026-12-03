package org.myweb.uniplace.domain.ai.application.usecase;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ContractRenewalRecommendUseCase extends AbstractForwardUseCase {

    private static final BigDecimal RENT_WINDOW = BigDecimal.valueOf(200_000);
    private static final BigDecimal MAX_RENT = BigDecimal.valueOf(999_999_999_999L);
    private static final int MAX_RECOMMENDATIONS = 3;

    private final RoomRepository rooms;
    private final ContractRepository contracts;
    private final Clock bookingClock;

    public ContractRenewalRecommendUseCase(AiGateway aiGateway, RoomRepository rooms,
                                           ContractRepository contracts, Clock bookingClock) {
        super(aiGateway);
        this.rooms = rooms;
        this.contracts = contracts;
        this.bookingClock = bookingClock;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        var slots = request.getSlots() == null ? Map.<String, Object>of() : request.getSlots();
        LocalDate today = LocalDate.now(bookingClock);
        Integer requestedRoom = integerSlot(slots, "roomId", "room_id");
        Contract active = resolveActiveContract(request.getUserId(), requestedRoom, today);
        Room occupied = active == null ? null : active.getRoom();

        Integer buildingId = integerSlot(slots, "buildingId", "building_id");
        if (buildingId == null && occupied != null) {
            buildingId = occupied.getBuilding().getBuildingId();
        }
        Integer currentRoom = occupied == null ? requestedRoom : occupied.getRoomId();
        BigDecimal rent = rentSlot(slots);
        if (rent == null && active != null) {
            rent = active.getRentPrice();
        }
        Object contractEnd = slotValue(slots, "contractEnd", "contract_end");
        if (contractEnd == null && active != null && active.getContractEnd() != null) {
            contractEnd = active.getContractEnd().toString();
        }

        BigDecimal minRent = rent == null ? null : rent.subtract(RENT_WINDOW).max(BigDecimal.ZERO);
        BigDecimal maxRent = rent == null ? null : rent.add(RENT_WINDOW);
        var candidates = rooms.findRenewalCandidates(buildingId, currentRoom, rent, minRent, maxRent,
            PageRequest.of(0, MAX_RECOMMENDATIONS));

        Map<String, Object> criteria = new HashMap<>();
        criteria.put("buildingId", buildingId);
        criteria.put("roomId", currentRoom);
        criteria.put("rentPrice", rent);
        criteria.put("contractEnd", contractEnd);
        criteria.put("asOfDate", today.toString());
        criteria.put("items", candidates.stream().map(this::toItem).toList());
        return super.execute(AiGatewayRequest.builder()
            .intent(request.getIntent())
            .userId(request.getUserId())
            .userSegment(request.getUserSegment())
            .prompt(request.getPrompt())
            .slots(criteria)
            .build());
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.CONTRACT_RENEWAL_RECOMMEND;
    }

    private Contract resolveActiveContract(String userId, Integer requestedRoom, LocalDate today) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        var active = contracts.findActiveContractsWithRoomAndBuilding(userId, ContractStatus.active, today);
        if (requestedRoom != null) {
            for (Contract contract : active) {
                if (requestedRoom.equals(contract.getRoom().getRoomId())) {
                    return contract;
                }
            }
        }
        return active.isEmpty() ? null : active.getFirst();
    }

    private Map<String, Object> toItem(Room room) {
        return Map.of(
            "room_id", room.getRoomId(),
            "name", room.getBuilding().getBuildingNm() + " #" + room.getRoomNo(),
            "building_id", room.getBuilding().getBuildingId(),
            "rent_price", room.getRentPrice(),
            "popularity", 0
        );
    }

    private Integer integerSlot(Map<String, Object> slots, String camel, String snake) {
        Object value = slotValue(slots, camel, snake);
        try {
            return value == null ? null : Integer.valueOf(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BigDecimal rentSlot(Map<String, Object> slots) {
        Object value = slotValue(slots, "rentPrice", "rent_price");
        if (value == null) {
            return null;
        }
        try {
            var amount = new BigDecimal(value.toString()).stripTrailingZeros();
            return amount.signum() >= 0 && amount.scale() <= 0 && amount.compareTo(MAX_RENT) <= 0
                ? amount.setScale(0) : null;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    private Object slotValue(Map<String, Object> slots, String camel, String snake) {
        Object value = firstValue(slots, camel, snake);
        if (value == null && slots.get("slots") instanceof Map<?, ?> nested) {
            value = firstValue(nested, camel, snake);
        }
        return value;
    }

    private Object firstValue(Map<?, ?> slots, String camel, String snake) {
        Object value = slots.get(camel);
        return value != null ? value : slots.get(snake);
    }
}
