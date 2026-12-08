package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import org.myweb.uniplace.domain.payment.api.dto.request.AdminOrderRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentRefundResponse;

public interface RefundService {

    PaymentRefundResponse refund(String userId, PaymentRefundRequest request);

    PaymentRefundResponse refundAsAdmin(Integer paymentId, BigDecimal requestedPrice, String reason);

    PaymentRefundResponse refundOrderAsAdmin(Integer paymentId, AdminOrderRefundRequest request);
}
