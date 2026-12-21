package org.myweb.uniplace.domain.buildingaccess;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

import static org.myweb.uniplace.domain.buildingaccess.BuildingAccess.*;

@RestController
@RequiredArgsConstructor
public class BuildingAccessController {
    private static final String ADMIN = "/admin/buildings/{buildingId}/delegations";
    private final BuildingDelegations delegations;
    private final BuildingStatusService statuses;

    @PostMapping(ADMIN)
    public ResponseEntity<ApiResponse<Delegation>> grant(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @Valid @RequestBody Grant request) {
        return noStore(delegations.grant(actor, buildingId, request));
    }

    @PostMapping(ADMIN + "/{delegationId}/revoke")
    public ResponseEntity<ApiResponse<Delegation>> revoke(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @PathVariable int delegationId) {
        return noStore(delegations.revoke(actor, buildingId, delegationId));
    }

    @GetMapping(ADMIN)
    public ResponseEntity<ApiResponse<PageResponse<Delegation>>> history(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return noStore(delegations.history(actor, buildingId, BuildingAccess.page(page, size)));
    }

    @GetMapping("/building-access/me")
    public ResponseEntity<ApiResponse<List<Delegation>>> mine(@AuthenticationPrincipal AuthUser actor) {
        return noStore(delegations.mine(actor));
    }

    @GetMapping("/building-access/{buildingId}/contracts")
    public ResponseEntity<ApiResponse<PageResponse<ContractRow>>> contracts(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return noStore(statuses.contracts(actor, buildingId, BuildingAccess.page(page, size)));
    }

    @GetMapping("/building-access/{buildingId}/inspections")
    public ResponseEntity<ApiResponse<PageResponse<InspectionRow>>> inspections(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return noStore(statuses.inspections(actor, buildingId, BuildingAccess.page(page, size)));
    }

    @PostMapping("/building-access/{buildingId}/summary")
    public ResponseEntity<ApiResponse<Summary>> summary(@AuthenticationPrincipal AuthUser actor,
            @PathVariable int buildingId, @RequestParam(required = false) Scope scope) {
        if (scope == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return noStore(statuses.summary(actor, buildingId, scope));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidArgument() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(ApiResponse.error(ErrorCode.BAD_REQUEST));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(value));
    }
}
