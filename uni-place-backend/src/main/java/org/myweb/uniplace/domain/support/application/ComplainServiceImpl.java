package org.myweb.uniplace.domain.support.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainCreateRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainReplyRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainSearchRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainUpdateRequest;
import org.myweb.uniplace.domain.support.api.dto.response.ComplainResponse;
import org.myweb.uniplace.domain.ai.application.moderation.BannedWordService;
import org.myweb.uniplace.domain.commoncode.repository.CommonCodeRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.support.domain.entity.Complain;
import org.myweb.uniplace.domain.support.domain.enums.ComplainImportance;
import org.myweb.uniplace.domain.support.domain.enums.ComplainStatus;
import org.myweb.uniplace.domain.support.repository.ComplainRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.domain.file.repository.UploadFileRepository;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.myweb.uniplace.global.security.CurrentViewer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ComplainServiceImpl implements ComplainService {

    private static final String DEFAULT_SUPPORT_CODE = "SUP_GENERAL";

    private final ComplainRepository     complainRepository;
    private final CommonCodeRepository   commonCodeRepository;
    private final NotificationService    notificationService;
    private final ComplaintDeliveryQueue deliveryQueue;
    private final BannedWordService bannedWordService;
    private final CurrentAdministrator administrators;
    private final UploadFileRepository attachments;

    // -------------------------------------------------------
    // 조회
    // -------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ComplainResponse> search(ComplainSearchRequest request, Pageable pageable) {
        String normalizedCode = normalizeSupportCodeForFilter(request.getCode());
        var viewer = CurrentViewer.current(administrators);
        if (!viewer.administrator()) {
            var byDate = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                    Sort.by(Sort.Direction.DESC, "createdAt", "compId"));
            return PageResponse.of(complainRepository.searchMine(viewer.userId(), normalizedCode,
                    request.getCompSt(), request.getKeyword(), byDate).map(row -> ComplainResponse.from(row, false)));
        }
        Page<Complain> page = complainRepository.search(
                request.getUserId(),
                normalizedCode,
                request.getCompSt(),
                request.getImportance(),
                request.getKeyword(),
                pageable
        );
        return PageResponse.of(page.map(row -> ComplainResponse.from(row, true)));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ComplainResponse> getMyList(String userId, Pageable pageable) {
        boolean admin = CurrentViewer.current(administrators).administrator();
        return PageResponse.of(
                complainRepository.findByUserId(userId, pageable).map(row -> ComplainResponse.from(row, admin))
        );
    }

    @Override
    @Transactional(readOnly = true)
    public ComplainResponse get(Integer compId) {
        Complain complain = complainRepository.findById(compId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COMPLAIN_NOT_FOUND));
        return ComplainResponse.from(complain, CurrentViewer.current(administrators).administrator());
    }

    // -------------------------------------------------------
    // 민원 등록
    // -------------------------------------------------------

    @Override
    public ComplainResponse create(String userId, ComplainCreateRequest request) {

    	String filteredTitle = bannedWordService.filter(request.getCompTitle());
    	String filteredContent = bannedWordService.filter(request.getCompCtnt());
    	
        // 1. 민원 저장
        Complain complain = Complain.builder()
                .compTitle(filteredTitle)
                .userId(userId)
                .compCtnt(filteredContent)
                .code(normalizeSupportCodeForWrite(request.getCode()))
                .build();
        Complain saved = complainRepository.save(complain);

        deliveryQueue.enqueue(saved.getCompId());

        return ComplainResponse.from(saved, CurrentViewer.current(administrators).administrator());
    }

    // -------------------------------------------------------
    // 수정 / 상태변경 / 답변 / 삭제
    // -------------------------------------------------------

    @Override
    public ComplainResponse update(Integer compId, ComplainUpdateRequest request) {
        Complain complain = lockComplaint(compId);
        boolean wasUrgent = ComplaintPriority.urgent(complain.getCompTitle(), complain.getCompCtnt());
        complain.update(bannedWordService.filter(request.getCompTitle()),
                bannedWordService.filter(request.getCompCtnt()));
        if (!wasUrgent && complain.getImportance() != ComplainImportance.high
                && ComplaintPriority.urgent(complain.getCompTitle(), complain.getCompCtnt())) {
            deliveryQueue.enqueue(compId);
        }
        return ComplainResponse.from(complain, CurrentViewer.current(administrators).administrator());
    }

    @Override
    public ComplainResponse updateStatus(Integer compId, ComplainUpdateRequest request) {
        if (request.getCompSt() == null) throw new BusinessException(ErrorCode.BAD_REQUEST);
        Complain complain = lockComplaint(compId);
        if (complain.getCompSt() != request.getCompSt()) {
            checkStatus(complain, request.getExpectedCompSt());
            complain.updateStatus(request.getCompSt());
        }
        return ComplainResponse.from(complain, CurrentViewer.current(administrators).administrator());
    }

    @Override
    public ComplainResponse createReply(Integer compId, ComplainReplyRequest request) {
        Complain complain = lockComplaint(compId);
        String reply = request.getReplyCtnt().strip();
        String current = complain.getReplyCtnt() == null ? "" : complain.getReplyCtnt();
        // A lost response may be retried after a subsequent status change. Preserve that decision.
        if ("Y".equals(complain.getReplyCk()) && reply.equals(current)) {
            return ComplainResponse.from(complain, CurrentViewer.current(administrators).administrator());
        }
        checkStatus(complain, request.getExpectedCompSt());
        if (request.getExpectedReplyCtnt() != null && !request.getExpectedReplyCtnt().equals(current)) {
            throw new BusinessException(ErrorCode.COMPLAIN_CHANGED);
        }

        // The reply, status and owner notification must commit together.
        complain.markReplied(request.getCompSt(), reply);
        notificationService.notifyUser(complain.getUserId(), NotificationType.COMP_REPLIED.name(),
                "접수하신 민원에 답변이 등록되었습니다.", null, TargetType.support, compId,
                "/support/complain/" + compId);
        return ComplainResponse.from(complain, CurrentViewer.current(administrators).administrator());
    }

    private Complain lockComplaint(Integer compId) {
        return complainRepository.lockForDelivery(compId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COMPLAIN_NOT_FOUND));
    }

    private static void checkStatus(Complain complaint, ComplainStatus expected) {
        if (expected != null && complaint.getCompSt() != expected) {
            throw new BusinessException(ErrorCode.COMPLAIN_CHANGED);
        }
    }

    @Override
    public void delete(Integer compId) {
        if (!complainRepository.existsById(compId)) {
            throw new BusinessException(ErrorCode.COMPLAIN_NOT_FOUND);
        }
        attachments.softDeleteAttachments("COMPLAIN", List.of(compId));
        complainRepository.deleteById(compId);
    }

    // -------------------------------------------------------
    // 코드 정규화 유틸
    // -------------------------------------------------------

    private String normalizeSupportCodeForFilter(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) return null;
        String mapped = mapSupportCode(rawCode);
        if ("ALL".equalsIgnoreCase(mapped)) return null;
        return commonCodeRepository.existsByCode(mapped) ? mapped : null;
    }

    private String normalizeSupportCodeForWrite(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) return DEFAULT_SUPPORT_CODE;
        String mapped = mapSupportCode(rawCode);
        if ("ALL".equalsIgnoreCase(mapped)) return DEFAULT_SUPPORT_CODE;
        if (mapped.startsWith("COMP_")) return mapped;
        return commonCodeRepository.existsByCode(mapped) ? mapped : DEFAULT_SUPPORT_CODE;
    }

    private String mapSupportCode(String rawCode) {
        String normalized = rawCode.trim().toUpperCase();
        return switch (normalized) {
            case "SUP_GENERAL", "GENERAL" -> "SUP_GENERAL";
            case "SUP_BILLING", "BILLING" -> "SUP_BILLING";
            case "COMP_PERSONAL", "COMP_FACILITY", "COMP_NOISE",
                 "COMP_CONTRACT", "COMP_SAFETY", "COMP_ETC" -> normalized;
            default -> {
                if (normalized.startsWith("COMP_")) yield normalized;
                yield normalized;
            }
        };
    }
}
