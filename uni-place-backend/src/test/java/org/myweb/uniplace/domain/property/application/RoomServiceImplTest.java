package org.myweb.uniplace.domain.property.application;

import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

class RoomServiceImplTest {
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final FileService files = mock(FileService.class);
    private final RoomServiceImpl service = new RoomServiceImpl(rooms, mock(BuildingRepository.class), files);
    private final Building building = Building.builder().buildingId(12).build();
    private final Room room = Room.builder().roomId(57).building(building).roomSt(RoomStatus.contracted).build();

    @ParameterizedTest
    @CsvSource({
            // minSize, maxSize, minCapacity, maxCapacity, effective minSize, effective minCapacity
            ", 25, , 2, 0, 1",
            ", 0, , , 0, ",
            ", , , 1, , 1",
            "22.75, 25, 2, 3, 22.75, 2",
            "-1, , 0, , 0, 1"
    })
    void appliesValidMinimumsOnlyToFilteredRoomDimensions(BigDecimal minSize, BigDecimal maxSize,
            Integer minCapacity, Integer maxCapacity, BigDecimal expectedSize, Integer expectedCapacity) {
        var request = RoomSearchRequest.builder().minRoomSize(minSize).maxRoomSize(maxSize)
                .minRoomCapacity(minCapacity).maxRoomCapacity(maxCapacity).build();
        var page = PageRequest.of(0, 30);
        var size = ArgumentCaptor.forClass(BigDecimal.class);
        var capacity = ArgumentCaptor.forClass(Integer.class);
        when(rooms.searchWithFilters(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                size.capture(), eq(maxSize), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), capacity.capture(), eq(maxCapacity),
                isNull(), isNull(), isNull(), eq(page))).thenReturn(Page.empty(page));

        service.searchPage(request, page);

        assertThat(size.getValue()).isEqualTo(expectedSize);
        assertThat(capacity.getValue()).isEqualTo(expectedCapacity);
    }

    @Test
    void deletedBuildingHidesEvenAnUndeletedRoomFromPublicDetail() {
        building.softDelete();
        when(rooms.findById(57)).thenReturn(Optional.of(room));

        assertThatExceptionOfType(BusinessException.class).isThrownBy(() -> service.getRoom(57))
                .extracting(BusinessException::getErrorCode).isEqualTo(ErrorCode.ROOM_NOT_FOUND);
        verifyNoInteractions(files);
        assertThat(service.getRoomForAdmin(57).detail().getRoomId()).isEqualTo(57);
    }

    @Test
    void occupiedRoomInActiveBuildingRemainsVisible() {
        when(rooms.findById(57)).thenReturn(Optional.of(room));

        assertThat(service.getRoom(57).getRoomSt()).isEqualTo(RoomStatus.contracted);
    }
}
