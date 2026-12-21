package org.myweb.uniplace.domain.billing.api.admin;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.billing.api.dto.request.MonthlyChargeCreateRequest;
import org.myweb.uniplace.domain.billing.api.dto.response.MonthlyChargeDetailResponse;
import org.myweb.uniplace.domain.billing.api.dto.response.MonthlyChargeResponse;
import org.myweb.uniplace.domain.billing.application.MonthlyChargeService;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/monthly-charges")
public class AdminMonthlyChargeController {

    private final MonthlyChargeService monthlyChargeService;
    private final MonthlyChargeRepository monthlyChargeRepository;

    @GetMapping
    public ResponseEntity<ApiResponse<List<MonthlyChargeResponse>>> list(
            @RequestParam(value = "contractId", required = false) Integer contractId
    ) {
        List<MonthlyChargeResponse> data = monthlyChargeRepository.findAdminList(contractId).stream()
                .map(row -> new MonthlyChargeResponse(row.getCharge(), row.getPaymentDay()))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    @GetMapping("/{chargeId}")
    public ResponseEntity<ApiResponse<MonthlyChargeDetailResponse>> detail(
            @PathVariable("chargeId") Integer chargeId
    ) {
        var row = monthlyChargeRepository.findDetails(chargeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BILLING_CHARGE_NOT_FOUND));

        return ResponseEntity.ok(ApiResponse.ok(new MonthlyChargeDetailResponse(row.getCharge(), row.getPaymentDay())));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<MonthlyChargeResponse>> create(
            @Valid @RequestBody MonthlyChargeCreateRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.ok(
                monthlyChargeService.create(request)
        ));
    }
}
