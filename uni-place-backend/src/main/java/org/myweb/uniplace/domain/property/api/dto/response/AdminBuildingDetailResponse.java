package org.myweb.uniplace.domain.property.api.dto.response;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.property.domain.entity.Building;

public record AdminBuildingDetailResponse(
        @JsonUnwrapped BuildingDetailResponse detail,
        String buildingLessorRrn
) {
    public static AdminBuildingDetailResponse fromEntity(Building b, List<FileResponse> files) {
        return new AdminBuildingDetailResponse(BuildingDetailResponse.fromEntity(b, files),
                b.getBuildingLessorRrn());
    }
}
