package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

@Component
public class ContractAnomalyUseCase extends AbstractForwardUseCase {

    private final ContractRepository contractRepository;
    private final Clock bookingClock;

    public ContractAnomalyUseCase(AiGateway aiGateway, ContractRepository contractRepository, Clock bookingClock) {
        super(aiGateway);
        this.contractRepository = contractRepository;
        this.bookingClock = bookingClock;
    }

    @Override
    public AiGatewayResponse execute(AiGatewayRequest request) {
        String userId = request.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        // Keep accepting legacy request fields, but only send facts from the signed-in account.
        List<Contract> history = contractRepository.findTop30ByUser_UserIdOrderByCreatedAtDescContractIdDesc(userId);
        Map<String, Object> slots = new HashMap<>();
        slots.put("contractCount", history.size());
        slots.put("patternScore", estimatePatternScore(history));
        slots.put("items", toItems(history));
        if (!history.isEmpty()) {
            Contract latest = history.getFirst();
            slots.put("contractSt", latest.getContractSt().name());
            if (latest.getCreatedAt() != null) {
                slots.put("createdAt", latest.getCreatedAt().toString());
            }
        }
        return super.execute(AiGatewayRequest.builder()
                .intent(getIntent()).userId(userId).slots(slots).build());
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.CONTRACT_ANOMALY_DETECTION;
    }

    private List<Map<String, Object>> toItems(List<Contract> history) {
        return history.stream()
            .map(contract -> {
                Map<String, Object> item = new HashMap<>();
                item.put("contract_st", contract.getContractSt() != null ? contract.getContractSt().name() : null);
                item.put("created_at", contract.getCreatedAt() != null ? contract.getCreatedAt().toString() : null);
                return item;
            })
            .toList();
    }

    private double estimatePatternScore(List<Contract> history) {
        if (history.isEmpty()) {
            return 0.35;
        }

        int total = history.size();
        LocalDateTime now = LocalDateTime.now(bookingClock);
        int within24h = 0;
        int within1h = 0;
        int requestedLike = 0;
        int nightCount = 0;

        for (Contract contract : history) {
            ContractStatus status = contract.getContractSt();
            if (status == ContractStatus.requested || status == ContractStatus.approved) {
                requestedLike++;
            }

            LocalDateTime createdAt = contract.getCreatedAt();
            if (createdAt == null || createdAt.isAfter(now)) {
                continue;
            }

            if (!createdAt.isBefore(now.minusHours(24))) {
                within24h++;
            }
            if (!createdAt.isBefore(now.minusHours(1))) {
                within1h++;
            }

            int hour = createdAt.getHour();
            if (hour <= 5) {
                nightCount++;
            }
        }

        double score = 0.22;
        if (total >= 5) {
            score += 0.12;
        }
        if (total >= 10) {
            score += 0.13;
        }
        if (within24h >= 3) {
            score += 0.2;
        }
        if (within1h >= 2) {
            score += 0.15;
        }

        double requestedRatio = total == 0 ? 0.0 : (double) requestedLike / total;
        if (requestedRatio >= 0.7) {
            score += 0.1;
        }

        double nightRatio = total == 0 ? 0.0 : (double) nightCount / total;
        if (nightRatio >= 0.5) {
            score += 0.08;
        }

        if (score < 0.0) {
            return 0.0;
        }
        return Math.min(score, 0.95);
    }
}
