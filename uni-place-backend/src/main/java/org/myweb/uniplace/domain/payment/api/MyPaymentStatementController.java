package org.myweb.uniplace.domain.payment.api;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.ai.exception.AiServiceException;
import org.myweb.uniplace.domain.payment.application.query.MonthlyStatementReader;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MyPaymentStatementController {
    private final MonthlyStatementReader statements;
    private final AiGateway gateway;

    public record Selection(String month, String targetType) {}
    public record Download(String month, int paymentCount, String downloadUrl) {}

    @PostMapping("/payments/my/monthly-statement")
    public ApiResponse<Download> create(@AuthenticationPrincipal AuthUser account, @RequestBody Selection selection) {
        if (account == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        if ("guest".equalsIgnoreCase(account.getRole())) throw new BusinessException(ErrorCode.FORBIDDEN);
        String month = selection.month();
        String type = selection.targetType();
        if (month == null || !month.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")
                || (type != null && !Set.of("monthly_charge", "order").contains(type))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        String owner = account.getUserId();
        var statement = statements.read(owner, YearMonth.parse(month), type);
        var slots = new HashMap<String, Object>();
        slots.put("month", month);
        slots.put("targetType", type);
        slots.put("payments", statement.payments());
        slots.put("totals", statement.totals());
        var request = AiGatewayRequest.builder().intent(AiIntent.PAYMENT_MONTHLY_STATEMENT)
                .userId(owner).slots(slots).build();
        try {
            var response = gateway.execute(request);
            var metadata = response == null ? null : response.getMetadata();
            int count = statement.payments().size();
            if (metadata == null || !month.equals(metadata.get("month"))
                    || !Integer.valueOf(count).equals(metadata.get("payment_count"))
                    || !(metadata.get("download_url") instanceof String url)
                    || !url.matches("/api/files/[1-9][0-9]*/download")) {
                throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
            }
            return ApiResponse.ok(new Download(month, count, url));
        } catch (AiServiceException e) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
    }
}
