package org.myweb.uniplace.domain.payment.application.gateway.exception;

import lombok.Getter;
import org.springframework.web.client.RestClient;

@Getter
public class PaymentGatewayException extends RuntimeException {

    private final String provider;
    private final String gatewayErrorCode;

    public PaymentGatewayException(String provider, String gatewayErrorCode, String message, Throwable cause) {
        super(message, cause);
        this.provider = provider;
        this.gatewayErrorCode = gatewayErrorCode;
    }

    public PaymentGatewayException(String provider, String message, Throwable cause) {
        this(provider, null, message, cause);
    }

    // Gateway error bodies can contain payment keys and payer information.
    public static RestClient.ResponseSpec.ErrorHandler httpError(String provider) {
        return (request, response) -> {
            throw new PaymentGatewayException(provider, String.valueOf(response.getStatusCode().value()),
                    "Payment gateway HTTP error", null);
        };
    }
}
