package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentRefundResponse;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;

public interface RefundService {

    PaymentRefundResponse refund(String userId, PaymentRefundRequest request);

    PaymentRefundResponse refundLockedPayment(Payment payment, BigDecimal requestedPrice, String reason);
}
