package org.myweb.uniplace.domain.ai.application.usecase;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.property.application.BuildingService;
import org.myweb.uniplace.domain.property.application.RoomService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.Page;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RoomAvailabilityUseCaseTest {
    @Test
    void invalidBudgetNeverBecomesAnUnfilteredRecommendation() {
        var gateway = mock(AiGateway.class);
        var rooms = mock(RoomService.class);
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(gateway, rooms, buildings);

        for (Object value : List.of(false, "unknown", "1e101", "1e-101", List.of(1))) {
            var request = AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                    .slots(Map.of("slots", Map.of("maxManageFee", value))).build();
            assertThatThrownBy(() -> useCase.execute(request))
                    .isInstanceOfSatisfying(BusinessException.class, error ->
                            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verifyNoInteractions(rooms, gateway);
    }
}
