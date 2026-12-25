package org.myweb.uniplace.domain.property.application;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.*;

class RoomServiceImplTest {
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final FileService files = mock(FileService.class);
    private final RoomServiceImpl service = new RoomServiceImpl(rooms, mock(BuildingRepository.class), files);
    private final Building building = Building.builder().buildingId(12).build();
    private final Room room = Room.builder().roomId(57).building(building).roomSt(RoomStatus.contracted).build();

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
