package org.myweb.uniplace.domain.ai.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;

class ContractAnomalyUseCaseTest {
    @ParameterizedTest
    @CsvSource({
            "2027-01-01T12:00:01, 0.22",
            "2027-01-01T12:00:00, 0.57",
            "2027-01-01T11:00:00, 0.57",
            "2027-01-01T10:59:59, 0.42",
            "2026-12-31T12:00:00, 0.42",
            "2026-12-31T11:59:59, 0.22"
    })
    void usesSeoulTimeForElapsedHistory(String created, double expected) {
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        var gateway = mock(AiGateway.class);
        var contracts = mock(ContractRepository.class);
        var contract = mock(Contract.class);
        when(contract.getContractSt()).thenReturn(ContractStatus.active);
        when(contract.getCreatedAt()).thenReturn(LocalDateTime.parse(created));
        when(contracts.findTop30ByUser_UserIdOrderByCreatedAtDescContractIdDesc("tenant"))
                .thenReturn(Collections.nCopies(3, contract));

        var risk = new ContractAnomalyUseCase(gateway, contracts, clock);
        risk.execute(AiGatewayRequest.builder().userId("tenant").build());

        var forwarded = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(forwarded.capture());
        var slots = forwarded.getValue().getSlots();
        assertThat((Double) slots.get("patternScore")).isCloseTo(expected, within(0.000001));
        assertThat(slots.get("contractCount")).isEqualTo(3);
    }
}
