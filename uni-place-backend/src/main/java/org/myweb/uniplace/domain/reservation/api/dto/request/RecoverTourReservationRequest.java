package org.myweb.uniplace.domain.reservation.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;

@Getter
public class RecoverTourReservationRequest extends LookupTourReservationRequest {

    @NotBlank
    @Pattern(regexp = "[0-9a-f]{32}")
    private String idempotencyKey;
}
