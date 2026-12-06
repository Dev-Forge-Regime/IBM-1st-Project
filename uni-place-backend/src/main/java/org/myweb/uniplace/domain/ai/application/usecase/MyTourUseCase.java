package org.myweb.uniplace.domain.ai.application.usecase;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.reservation.application.TourCredentialAttempts;
import org.myweb.uniplace.domain.reservation.application.TourPinProtection;
import org.myweb.uniplace.domain.reservation.domain.TourContact;
import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
public class MyTourUseCase extends AbstractForwardUseCase {

    private final TourReservationRepository tourRepository;
    private final TourCredentialAttempts credentialAttempts;
    private final TourPinProtection pinProtection;

    public MyTourUseCase(AiGateway aiGateway, TourReservationRepository tourRepository,
                         TourCredentialAttempts credentialAttempts, TourPinProtection pinProtection) {
        super(aiGateway);
        this.tourRepository = tourRepository;
        this.credentialAttempts = credentialAttempts;
        this.pinProtection = pinProtection;
    }

    @Override
    public AiGatewayResponse execute(AiGatewayRequest request) {
        Map<String, Object> slots = request.getSlots() == null ? Map.of() : request.getSlots();
        Map<?, ?> nested = slots.get("slots") instanceof Map<?, ?> values ? values : Map.of();
        String tourTel = credential(slots, nested, "tourTel", "tour_tel");
        String tourPwd = credential(slots, nested, "tourPwd", "tour_pwd");

        var reply = AiGatewayRequest.builder().intent(request.getIntent()).userId(request.getUserId());

        if (tourTel == null || tourPwd == null) {
            return super.execute(reply.slots(Map.of(
                "guide", "투어 예약 조회는 예약 시 등록한 전화번호와 비밀번호가 필요합니다."
            )).build());
        }

        credentialAttempts.check(tourTel);
        String phone = TourContact.normalize(tourTel);
        List<TourReservationEntity> tours = tourRepository
            .findByCredentials(phone, tourPwd, pinProtection.lookupTokens(phone, tourPwd), null, PageRequest.of(0, 10))
            .getContent();

        var items = tours.stream().map(t -> {
            Map<String, Object> item = new HashMap<>();
            item.put("tour_id", t.getTourId());
            item.put("tour_nm", t.getTourNm());
            item.put("tour_st", t.getTourSt() != null ? t.getTourSt().name() : null);
            item.put("start_at", t.getTourStartAt() != null ? t.getTourStartAt().toString() : null);
            item.put("end_at", t.getTourEndAt() != null ? t.getTourEndAt().toString() : null);
            if (t.getBuilding() != null) item.put("building_nm", t.getBuilding().getBuildingNm());
            if (t.getRoom() != null) item.put("room_no", t.getRoom().getRoomNo());
            return item;
        }).toList();

        return super.execute(reply.slots(Map.of("items", items)).build());
    }

    private String credential(Map<?, ?> slots, Map<?, ?> nested, String camel, String snake) {
        for (Map<?, ?> group : List.of(slots, nested)) {
            if (group.get(camel) instanceof String value && !value.isBlank()) return value;
            if (group.get(snake) instanceof String value && !value.isBlank()) return value;
        }
        return null;
    }

    @Override
    protected AiIntent getIntent() { return AiIntent.MY_TOUR; }
}
