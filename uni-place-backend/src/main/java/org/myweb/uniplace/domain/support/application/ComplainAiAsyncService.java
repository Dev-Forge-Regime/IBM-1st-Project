package org.myweb.uniplace.domain.support.application;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.support.domain.enums.ComplainImportance;
import org.myweb.uniplace.domain.support.infrastructure.ComplainAiClient;
import org.myweb.uniplace.domain.support.infrastructure.ComplainAiClient.AiClassifyResult;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Service
@RequiredArgsConstructor
public class ComplainAiAsyncService {
    private final ComplaintDeliveryQueue queue;
    private final ComplainAiClient client;

    // New submissions are dispatched after commit. A scheduled replay has no transaction.
    @Async
    @TransactionalEventListener(fallbackExecution = true)
    public void onSubmitted(ComplaintDeliveryQueue.Submitted event) {
        try {
            var claim = queue.claim(event.complaintId());
            if (claim == null) return;
            // No DB transaction is held while the AI service responds.
            var result = classify(claim.title(), claim.content());
            queue.complete(claim, result);
        } catch (RuntimeException ex) {
            log.warn("Complaint delivery pending compId={} errorType={}",
                event.complaintId(), ex.getClass().getSimpleName());
        }
    }

    private AiClassifyResult classify(String title, String content) {
        if (ComplaintPriority.urgent(title, content)) {
            return new AiClassifyResult(ComplainImportance.high, "안전사고 징후가 신고되어 즉시 확인이 필요합니다.");
        }
        var result = client.classify(title, content);
        if (result == null || result.importance() == null) {
            return new AiClassifyResult(ComplainImportance.medium, "자동 분류를 사용할 수 없어 담당자 확인이 필요합니다.");
        }
        String reason = result.reason() == null ? "" : result.reason();
        if (reason.codePointCount(0, reason.length()) > 500) {
            reason = reason.substring(0, reason.offsetByCodePoints(0, 500));
        }
        return new AiClassifyResult(result.importance(), reason);
    }
}
