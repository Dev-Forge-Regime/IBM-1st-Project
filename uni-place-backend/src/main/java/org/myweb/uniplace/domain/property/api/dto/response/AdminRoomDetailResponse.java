package org.myweb.uniplace.domain.property.api.dto.response;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;

public record AdminRoomDetailResponse(
        @JsonUnwrapped RoomDetailResponse detail,
        String buildingLessorRrn
) {
    public static AdminRoomDetailResponse fromEntity(Room e, List<FileResponse> files) {
        Building lessorBuilding = e.getBuilding();
        return new AdminRoomDetailResponse(RoomDetailResponse.fromEntity(e, files),
                lessorBuilding == null ? null : lessorBuilding.getBuildingLessorRrn());
    }
}
