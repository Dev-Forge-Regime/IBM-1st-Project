package org.myweb.uniplace.domain.inspection.domain.application;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.file.domain.entity.UploadFile;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.domain.file.repository.UploadFileRepository;
import org.myweb.uniplace.domain.inspection.api.dto.request.InspectionCreateRequest;
import org.myweb.uniplace.domain.inspection.api.dto.response.InspectionDetailResponse;
import org.myweb.uniplace.domain.inspection.api.dto.response.InspectionSummaryResponse;
import org.myweb.uniplace.domain.inspection.api.dto.response.MaintenanceTicketResponse;
import org.myweb.uniplace.domain.inspection.domain.entity.Inspection;
import org.myweb.uniplace.domain.inspection.domain.entity.MaintenanceTicket;
import org.myweb.uniplace.domain.inspection.domain.enums.InspectionSpaceType;
import org.myweb.uniplace.domain.inspection.domain.enums.InspectionStatus;
import org.myweb.uniplace.domain.inspection.domain.enums.TicketStatus;
import org.myweb.uniplace.domain.inspection.domain.infrastructure.InspectionAiClient;
import org.myweb.uniplace.domain.inspection.domain.infrastructure.InspectionAiClient.InspectionAiResult;
import org.myweb.uniplace.domain.inspection.domain.repository.InspectionRepository;
import org.myweb.uniplace.domain.inspection.domain.repository.MaintenanceTicketRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.storage.StorageService;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class InspectionServiceImpl implements InspectionService {

    private final InspectionRepository inspectionRepository;
    private final MaintenanceTicketRepository ticketRepository;
    private final FileService fileService;
    private final UploadFileRepository uploadFileRepository;
    private final InspectionAiClient aiClient;
    private final StorageService storageService;
    private final InspectionRequestRegistry requests;
    private final TransactionTemplate transactions;

    private static final String FILE_PARENT_TYPE = "INSPECTION";
    private static final int    TEMP_PARENT_ID   = 0;

    @Override
    public InspectionDetailResponse createInspection(InspectionCreateRequest request, MultipartFile afterImage,
                                                      String inspectorId) {
        InspectionPhoto photo = InspectionPhoto.fromUpload(afterImage);
        InspectionSpaceType spaceType = InspectionSpaceType.valueOf(request.getSpaceType());
        Integer beforeFileId = inspectionRepository.previousPhoto(spaceType.name(), request.getSpaceId(), null).orElse(null);

        InspectionAiResult result;
        try {
            result = aiClient.compare(readFileAsBase64(beforeFileId, ErrorCode.INSPECTION_INVALID_BASELINE),
                    photo.base64(), spaceType.name(), request.getSpaceId());
        } catch (BusinessException failure) {
            if (failure.getErrorCode() != ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE) {
                throw failure;
            }
            result = null;
        }

        Inspection inspection = newInspection(request, inspectorId, photo, spaceType, beforeFileId);
        if (result == null) {
            inspection.setInspectionStatus(InspectionStatus.analysis_failed);
            inspection.setAiSummary(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE.getMessage());
            return buildDetailResponse(inspectionRepository.save(inspection), List.of());
        }
        return saveAnalysis(inspection, result);
    }

    private Inspection newInspection(InspectionCreateRequest request, String inspectorId, InspectionPhoto photo,
                                     InspectionSpaceType spaceType, Integer beforeFileId) {
        return Inspection.builder()
                .spaceType(spaceType)
                .accessBuildingId(inspectionRepository.resolveBuilding(spaceType.name(), request.getSpaceId()).orElse(null))
                .spaceId(request.getSpaceId())
                .inspectorId(inspectorId)
                .beforeFileId(beforeFileId)
                .afterFileId(uploadPhoto(photo, "inspection"))
                .inspectionMemo(request.getInspectionMemo())
                .build();
    }

    @Override
    public InspectionDetailResponse queueInspection(InspectionCreateRequest request, MultipartFile afterImage,
                                                     String inspectorId) {
        InspectionPhoto photo = InspectionPhoto.fromUpload(afterImage);
        InspectionSpaceType type = InspectionSpaceType.valueOf(request.getSpaceType());
        var receipt = requests.reserve(inspectorId, request.getRequestId());
        if (receipt.photoHash() != null) {
            // A deleted inspection retains its receipt so a late replay cannot recreate it.
            var existing = getInspection(receipt.requireInspectionId());
            if (!existing.getSpaceType().equals(type.name()) || !existing.getSpaceId().equals(request.getSpaceId())
                    || !Objects.equals(existing.getInspectionMemo(), request.getInspectionMemo())
                    || !receipt.matches(photo)) {
                throw new BusinessException(ErrorCode.INSPECTION_REQUEST_CONFLICT);
            }
            return existing;
        }

        Inspection inspection = newInspection(request, inspectorId, photo, type, null);
        inspection.setBaselineFixed(false);
        inspection.queueAnalysis();
        inspectionRepository.save(inspection);
        requests.attach(inspectorId, request.getRequestId(), inspection.getInspectionId(), photo);
        return buildDetailResponse(inspection, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public InspectionDetailResponse getByRequestId(String inspectorId, String requestId) {
        return getInspection(requests.lookup(inspectorId, requestId));
    }

    @Override
    public InspectionDetailResponse queueRetry(Integer inspectionId, String analysisId) {
        Inspection inspection = lockedInspection(inspectionId);
        if ((inspection.getInspectionStatus() == InspectionStatus.analysis_failed
                || inspection.getInspectionStatus() == InspectionStatus.analysis_cancelled)
                && Objects.equals(inspection.getAnalysisId(), analysisId)) {
            inspection.queueAnalysis();
        }
        return buildDetailResponse(inspection, ticketRepository.findByInspectionId(inspectionId));
    }

    @Override
    public InspectionDetailResponse cancelAnalysis(Integer inspectionId, String analysisId) {
        Inspection inspection = lockedInspection(inspectionId);
        inspection.cancelAnalysis(analysisId);
        return buildDetailResponse(inspection, ticketRepository.findByInspectionId(inspectionId));
    }

    private Inspection lockedInspection(Integer inspectionId) {
        return inspectionRepository.findByIdForUpdate(inspectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INSPECTION_NOT_FOUND));
    }

    @Override
    public InspectionDetailResponse retryAnalysis(Integer inspectionId) {
        Inspection inspection = lockedInspection(inspectionId);
        if (inspection.getAnalysisId() != null || inspection.getInspectionStatus() != InspectionStatus.analysis_failed) {
            return buildDetailResponse(inspection, ticketRepository.findByInspectionId(inspectionId));
        }

        InspectionAiResult result = aiClient.compare(
                readFileAsBase64(inspection.getBeforeFileId(), ErrorCode.INSPECTION_INVALID_BASELINE),
                readFileAsBase64(inspection.getAfterFileId(), ErrorCode.INSPECTION_INVALID_IMAGE),
                inspection.getSpaceType().name(), inspection.getSpaceId());
        return saveAnalysis(inspection, result);
    }

    // The claim commits before storage or AI calls. Cancellation and deletion can proceed during either call.
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean processNextAnalysis() {
        Inspection claim = transactions.execute(tx -> inspectionRepository.lockNextPending().map(inspection -> {
            if (!inspection.isBaselineFixed()) {
                inspection.setBeforeFileId(inspectionRepository.previousPhoto(inspection.getSpaceType().name(),
                        inspection.getSpaceId(), inspection.getInspectionId()).orElse(null));
                inspection.setBaselineFixed(true);
            }
            inspection.setInspectionStatus(InspectionStatus.analysis_running);
            inspection.setAnalysisStartedAt(LocalDateTime.now(ZoneOffset.UTC));
            return inspection;
        }).orElse(null));
        if (claim == null) {
            return false;
        }
        try {
            String before = readFileAsBase64(claim.getBeforeFileId(), ErrorCode.INSPECTION_INVALID_BASELINE);
            String after = readFileAsBase64(claim.getAfterFileId(), ErrorCode.INSPECTION_INVALID_IMAGE);
            compareWhileActive(claim, before, after).ifPresent(result ->
                    transactions.executeWithoutResult(tx -> currentAttempt(claim).ifPresent(inspection -> {
                        inspection.setAnalysisStartedAt(null);
                        saveAnalysis(inspection, result);
                    })));
        } catch (RuntimeException failure) {
            log.warn("Inspection analysis failed inspectionId={} type={}",
                    claim.getInspectionId(), failure.getClass().getSimpleName());
            var reason = failure instanceof BusinessException error ? error.getErrorCode()
                    : ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE;
            transactions.executeWithoutResult(tx -> currentAttempt(claim).ifPresent(inspection -> {
                inspection.setAnalysisStartedAt(null);
                inspection.setInspectionStatus(InspectionStatus.analysis_failed);
                inspection.setAiSummary(reason.getMessage());
            }));
        }
        return true;
    }

    private Optional<InspectionAiResult> compareWhileActive(Inspection claim, String before, String after) {
        var call = new FutureTask<>(() ->
                aiClient.compare(before, after, claim.getSpaceType().name(), claim.getSpaceId()));
        if (!isRunning(claim)) {
            return Optional.empty();
        }
        Thread.startVirtualThread(call);
        try {
            while (true) {
                try {
                    return Optional.of(call.get(1, TimeUnit.SECONDS));
                } catch (TimeoutException waiting) {
                    // Cancellation can be committed by a different Spring instance.
                    if (!isRunning(claim)) {
                        return Optional.empty();
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException(failure.getCause());
        } finally {
            call.cancel(true);
        }
    }

    private boolean isRunning(Inspection claim) {
        return inspectionRepository.existsByInspectionIdAndAnalysisIdAndInspectionStatus(
                claim.getInspectionId(), claim.getAnalysisId(), InspectionStatus.analysis_running);
    }

    private Optional<Inspection> currentAttempt(Inspection claim) {
        return inspectionRepository.findByIdForUpdate(claim.getInspectionId())
                .filter(current -> current.getInspectionStatus() == InspectionStatus.analysis_running
                        && claim.getAnalysisId().equals(current.getAnalysisId()));
    }

    private InspectionDetailResponse saveAnalysis(Inspection inspection, InspectionAiResult result) {
        InspectionPhoto diff = decodeDiff(result.diffImageB64());
        if (diff != null) {
            inspection.setDiffFileId(uploadPhoto(diff, "comparison"));
        }
        inspection.setChangePercent(BigDecimal.valueOf(result.changePercent()));
        inspection.setAiSummary(result.aiSummary());
        if (result.isFirstInspection()) {
            inspection.setInspectionStatus(InspectionStatus.completed);
        } else if (!result.hasSignificantChange()) {
            inspection.setInspectionStatus(InspectionStatus.no_change);
        } else {
            inspection.setInspectionStatus(result.detectedIssues().isEmpty()
                    ? InspectionStatus.completed : InspectionStatus.issue_detected);
        }
        Inspection saved = inspectionRepository.save(inspection);
        var tickets = result.detectedIssues().stream()
                .map(issue -> MaintenanceTicket.builder()
                        .inspectionId(saved.getInspectionId())
                        .spaceType(saved.getSpaceType())
                        .spaceId(saved.getSpaceId())
                        .issueType(issue.issueType())
                        .severity(issue.severity())
                        .description(issue.description())
                        .ticketStatus(TicketStatus.open)
                        .build())
                .toList();
        return buildDetailResponse(saved, tickets.isEmpty() ? tickets : ticketRepository.saveAll(tickets));
    }

    @Override
    @Transactional(readOnly = true)
    public InspectionDetailResponse getInspection(Integer inspectionId) {
        Inspection inspection = inspectionRepository.findById(inspectionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INSPECTION_NOT_FOUND));
        return buildDetailResponse(inspection, ticketRepository.findByInspectionId(inspectionId));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<InspectionSummaryResponse> getInspectionsBySpace(
            String spaceType, Integer spaceId, Pageable pageable
    ) {
        InspectionSpaceType type = InspectionSpaceType.valueOf(spaceType);
        return inspectionRepository
                .findBySpaceTypeAndSpaceIdOrderByCreatedAtDesc(type, spaceId, pageable)
                .map(InspectionSummaryResponse::from);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<InspectionSummaryResponse> getAllInspections(Pageable pageable) {
        return inspectionRepository
                .findAllByOrderByCreatedAtDesc(pageable)
                .map(InspectionSummaryResponse::from);
    }

    @Override
    public MaintenanceTicketResponse updateTicketStatus(Integer ticketId, TicketStatus newStatus) {
        MaintenanceTicket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND));
        ticket.setTicketStatus(newStatus);
        MaintenanceTicket saved = ticketRepository.save(ticket);

        // ── 모든 티켓이 closed면 점검 상태를 completed로 자동 변경 ──────────
        if (newStatus == TicketStatus.closed) {
            List<MaintenanceTicket> allTickets = ticketRepository.findByInspectionId(ticket.getInspectionId());
            boolean allClosed = allTickets.stream()
                    .allMatch(t -> t.getTicketStatus() == TicketStatus.closed);
            if (allClosed) {
                inspectionRepository.findById(ticket.getInspectionId()).ifPresent(inspection -> {
                    inspection.setInspectionStatus(InspectionStatus.completed);
                    inspectionRepository.save(inspection);
                    log.info("[INSPECTION] 모든 티켓 종료 → 점검 상태 completed 자동 변경 - inspectionId={}",
                            ticket.getInspectionId());
                });
            }
        }

        return MaintenanceTicketResponse.from(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<MaintenanceTicketResponse> getOpenTickets(Pageable pageable) {
        // closed(종료)를 제외한 전체 티켓 반환 (open + in_progress + resolved)
        return ticketRepository
                .findByTicketStatusNotOrderByCreatedAtDesc(TicketStatus.closed, pageable)
                .map(MaintenanceTicketResponse::from);
    }

    @Override
    public void deleteInspection(Integer inspectionId) {
        Inspection inspection = lockedInspection(inspectionId);

        // ── 1. 연관 티켓 먼저 삭제 ──────────────────────────────────────────
        List<MaintenanceTicket> tickets = ticketRepository.findByInspectionId(inspectionId);
        if (!tickets.isEmpty()) {
            ticketRepository.deleteAll(tickets);
            log.info("[INSPECTION] 연관 티켓 {}개 삭제 - inspectionId={}", tickets.size(), inspectionId);
        }

        // ── 2. 파일 소프트 삭제 (after + diff만, before는 이전 점검 파일이라 삭제 X) ──
        List<Integer> fileIdsToDelete = new ArrayList<>();
        if (inspection.getAfterFileId() != null) fileIdsToDelete.add(inspection.getAfterFileId());
        if (inspection.getDiffFileId()  != null) fileIdsToDelete.add(inspection.getDiffFileId());
        if (!fileIdsToDelete.isEmpty()) {
            fileService.softDeleteFiles(fileIdsToDelete);
            log.info("[INSPECTION] 파일 {}개 소프트 삭제 - fileIds={}", fileIdsToDelete.size(), fileIdsToDelete);
        }

        // ── 3. 점검 레코드 삭제 ──────────────────────────────────────────────
        inspectionRepository.delete(inspection);
        log.info("[INSPECTION] 점검 삭제 완료 - inspectionId={}", inspectionId);
    }

    private String readFileAsBase64(Integer fileId, ErrorCode invalidPhoto) {
        if (fileId == null) {
            return null;
        }
        UploadFile file = photoFile(fileId).orElseThrow(() -> new BusinessException(invalidPhoto));
        try (var stream = storageService.read(file.getFilePath(), file.getRenameFilename())) {
            byte[] bytes = stream.readNBytes(InspectionPhoto.MAX_BYTES + 1);
            if (bytes.length == 0 || bytes.length > InspectionPhoto.MAX_BYTES) {
                throw new BusinessException(invalidPhoto);
            }
            return Base64.getEncoder().encodeToString(bytes);
        } catch (IOException e) {
            log.warn("Inspection photo read failed fileId={} type={}", fileId, e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE);
        }
    }

    private Optional<UploadFile> photoFile(Integer fileId) {
        return uploadFileRepository.findByFileIdAndDeleteYn(fileId, "N")
                .filter(file -> FileRefType.INSPECTION.matches(file.getFileParentType()));
    }

    private InspectionPhoto decodeDiff(String encoded) {
        if (encoded == null) {
            return null;
        }
        if (encoded.length() > ((InspectionPhoto.MAX_BYTES + 2) / 3) * 4) {
            log.warn("Inspection comparison image exceeds its size limit");
            return null;
        }
        try {
            return InspectionPhoto.fromBytes(Base64.getDecoder().decode(encoded));
        } catch (IllegalArgumentException | BusinessException e) {
            log.warn("Inspection comparison image could not be read");
            return null;
        }
    }

    private Integer uploadPhoto(InspectionPhoto photo, String filename) {
        FileResponse file = fileService.uploadFiles(FileUploadRequest.builder()
                .fileParentType(FILE_PARENT_TYPE)
                .fileParentId(TEMP_PARENT_ID)
                .files(List.of(photo.asUpload(filename)))
                .build()).getFiles().getFirst();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storageService.delete(file.getFilePath(), file.getRenameFilename());
                }
            }
        });
        return file.getFileId();
    }

    private InspectionDetailResponse buildDetailResponse(Inspection inspection, List<MaintenanceTicket> tickets) {
        var ticketResponses = tickets.stream().map(MaintenanceTicketResponse::from).toList();
        return InspectionDetailResponse.from(inspection, ticketResponses, id -> photoFile(id)
                .map(file -> FileResponse.fromEntity(file).getViewUrl())
                .orElse(null));
    }
}
