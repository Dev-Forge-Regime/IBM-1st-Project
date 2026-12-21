package org.myweb.uniplace.domain.inspection.domain.application;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.inspection.domain.repository.InspectionRepository;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "inspection.analysis.dispatch-enabled", matchIfMissing = true)
class InspectionAnalysisDispatcher {
    private static final int WORKERS = 2;
    private final InspectionService service;
    private final InspectionRepository inspections;
    private final ScheduledExecutorService workers = Executors.newScheduledThreadPool(WORKERS,
            Thread.ofPlatform().daemon().name("inspection-analysis-", 1).factory());

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        for (int i = 0; i < WORKERS; i++) {
            workers.scheduleWithFixedDelay(this::process, i * 500L, 1000, TimeUnit.MILLISECONDS);
        }
    }

    private void process() {
        try {
            service.processNextAnalysis();
        } catch (RuntimeException failure) {
            log.warn("Inspection worker failed type={}", failure.getClass().getSimpleName());
        }
    }

    // Never automatically send an interrupted request to the model a second time.
    @Scheduled(fixedDelay = 15000)
    void recover() {
        int expired = inspections.expireInterruptedAnalyses(ErrorCode.INSPECTION_ANALYSIS_UNAVAILABLE.getMessage());
        if (expired > 0) {
            log.warn("Interrupted inspection analyses awaiting manual retry count={}", expired);
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
