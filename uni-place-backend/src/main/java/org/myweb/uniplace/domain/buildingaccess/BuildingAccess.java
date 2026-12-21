package org.myweb.uniplace.domain.buildingaccess;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

public final class BuildingAccess {
    private BuildingAccess() {}

    public enum Scope { CONTRACT_READ, INSPECTION_READ }
    public enum Status { ACTIVE, REVOKED, EXPIRED }

    public record Grant(
            @NotBlank @Pattern(regexp = "[a-f0-9]{32}") String requestId,
            @NotBlank @Size(max = 50) String userId,
            @NotNull @Pattern(regexp = "CONTRACT_READ|INSPECTION_READ") String scope,
            @NotBlank String expiresAt) {}

    public record Delegation(int delegationId, int buildingId, String buildingName, String userId,
                             Scope scope, Instant grantedAt, Instant expiresAt, Instant revokedAt, Status status) {}

    public record ContractRow(int contractId, int roomNo, String contractStatus, LocalDate contractStart,
                              LocalDate contractEnd) {}

    public record InspectionRow(int inspectionId, String spaceType, int spaceId, String inspectionStatus,
                                LocalDateTime createdAt) {}

    public record Counts(Scope scope, Map<String, Long> counts) {}
    public record Summary(String answer) {}

    static PageRequest page(int number, int size) {
        if (number < 1 || size < 1 || size > 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return PageRequest.of(number - 1, size);
    }
}
