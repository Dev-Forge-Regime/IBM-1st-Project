package org.myweb.uniplace.domain.inspection.api.dto.response;

import lombok.Builder;
import lombok.Getter;
import org.myweb.uniplace.domain.inspection.domain.entity.Inspection;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Function;

@Getter
@Builder
public class InspectionDetailResponse {

    private Integer     inspectionId;
    private String      spaceType;
    private Integer     spaceId;
    private String      inspectorId;

    private Integer     beforeFileId;
    private String      beforeFileViewUrl;   // 환경에 맞는 이미지 URL

    private Integer     afterFileId;
    private String      afterFileViewUrl;    // 환경에 맞는 이미지 URL

    private Integer     diffFileId;
    private String      diffFileViewUrl;     // 환경에 맞는 이미지 URL

    private BigDecimal  changePercent;
    private String      inspectionStatus;
    private String      analysisId;
    private String      inspectionMemo;
    private String      aiSummary;
    private List<MaintenanceTicketResponse> tickets;
    private LocalDateTime createdAt;

    /**
     * Resolve URLs for the available photos.
     */
    public static InspectionDetailResponse from(
            Inspection inspection,
            List<MaintenanceTicketResponse> tickets,
            Function<Integer, String> photoUrl
    ) {
        String beforeViewUrl = resolveUrl(inspection.getBeforeFileId(), photoUrl);
        String afterViewUrl  = resolveUrl(inspection.getAfterFileId(), photoUrl);
        String diffViewUrl   = resolveUrl(inspection.getDiffFileId(), photoUrl);

        return InspectionDetailResponse.builder()
                .inspectionId(inspection.getInspectionId())
                .spaceType(inspection.getSpaceType().name())
                .spaceId(inspection.getSpaceId())
                .inspectorId(inspection.getInspectorId())
                .beforeFileId(inspection.getBeforeFileId())
                .beforeFileViewUrl(beforeViewUrl)
                .afterFileId(inspection.getAfterFileId())
                .afterFileViewUrl(afterViewUrl)
                .diffFileId(inspection.getDiffFileId())
                .diffFileViewUrl(diffViewUrl)
                .changePercent(inspection.getChangePercent())
                .inspectionStatus(inspection.getInspectionStatus().name())
                .analysisId(inspection.getAnalysisId())
                .inspectionMemo(inspection.getInspectionMemo())
                .aiSummary(inspection.getAiSummary())
                .tickets(tickets)
                .createdAt(inspection.getCreatedAt())
                .build();
    }

    private static String resolveUrl(Integer fileId, Function<Integer, String> photoUrl) {
        return fileId == null ? null : photoUrl.apply(fileId);
    }
}
