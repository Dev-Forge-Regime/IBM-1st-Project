package org.myweb.uniplace.domain.payment.domain.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "payment",
    uniqueConstraints = {
        @UniqueConstraint(name = "uq_payment_merchant_uid", columnNames = "merchant_uid"),
        @UniqueConstraint(name = "uq_payment_user_idempotency", columnNames = {"user_id", "idempotency_key"})
    },
    indexes = {
        @Index(name = "ix_payment_user", columnList = "user_id"),
        @Index(name = "ix_payment_provider", columnList = "provider, provider_payment_id"),
        @Index(name = "ix_payment_idempotency", columnList = "idempotency_key"),
        @Index(name = "ix_payment_target", columnList = "target_type, target_id")
    }
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class Payment {

    private static final String ST_READY = "ready";
    private static final String ST_PAID = "paid";
    private static final String ST_CANCELLED = "cancelled";
    private static final String ST_FAILED = "failed";
    private static final String ST_PENDING = "pending";
    private static final String ST_DISPUTED = "disputed";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "payment_id")
    private Integer paymentId;

    @Column(name = "user_id", nullable = false, length = 50)
    private String userId;

    @Column(name = "service_goods_id", nullable = false)
    private Integer serviceGoodsId;

    @Builder.Default
    @Column(name = "currency", nullable = false, columnDefinition = "CHAR(3)")
    private String currency = "KRW";

    @Column(name = "total_price", nullable = false, precision = 12, scale = 0)
    private BigDecimal totalPrice;

    @Builder.Default
    @Column(name = "captured_price", nullable = false, precision = 12, scale = 0)
    private BigDecimal capturedPrice = BigDecimal.ZERO;

    @Column(name = "payment_method_id")
    private Integer paymentMethodId;

    @Column(name = "provider", nullable = false, length = 20)
    private String provider;

    @Column(name = "provider_payment_id", length = 100)
    private String providerPaymentId;

    @Column(name = "merchant_uid", nullable = false, length = 100)
    private String merchantUid;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "target_id", nullable = false)
    private Integer targetId;

    @Column(name = "target_type", nullable = false, length = 20)
    private String targetType;

    @Column(name = "tax_scope_price", precision = 12, scale = 0)
    private BigDecimal taxScopePrice;

    @Column(name = "tax_ex_scope_price", precision = 12, scale = 0)
    private BigDecimal taxExScopePrice;

    @Column(name = "tax_free_price", precision = 12, scale = 0)
    private BigDecimal taxFreePrice;

    @Builder.Default
    @Column(name = "payment_st", nullable = false, length = 20)
    private String paymentSt = ST_READY;

    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "approval_requested_at")
    private LocalDateTime approvalRequestedAt;

    @Column(name = "approval_lookup_ref", length = 100)
    private String approvalLookupRef;

    public boolean hasUnresolvedApproval() {
        return isAwaitingApproval() && approvalRequestedAt != null;
    }

    public void requestApproval(LocalDateTime startedAt, String lookupReference) {
        this.approvalRequestedAt = startedAt;
        this.approvalLookupRef = lookupReference;
        markPending();
    }

    public boolean isAwaitingApproval() {
        return ST_READY.equalsIgnoreCase(paymentSt) || ST_PENDING.equalsIgnoreCase(paymentSt);
    }

    public void markPaid(LocalDateTime paidAt, BigDecimal capturedPrice) {
        approvalRequestedAt = null;
        approvalLookupRef = null;
        this.paymentSt = ST_PAID;
        this.paidAt = paidAt;
        if (capturedPrice != null) {
            this.capturedPrice = capturedPrice;
        }
    }

    public void markCanceled() {
        approvalRequestedAt = null;
        approvalLookupRef = null;
        this.paymentSt = ST_CANCELLED;
    }

    public void markReady() {
        approvalRequestedAt = null;
        approvalLookupRef = null;
        this.paymentSt = ST_READY;
    }

    public void markPending() {
        this.paymentSt = ST_PENDING;
    }

    public void markFailed() {
        this.paymentSt = ST_FAILED;
    }

    public void markDisputed() {
        this.paymentSt = ST_DISPUTED;
    }

    public void updateProviderPaymentId(String providerPaymentId) {
        this.providerPaymentId = providerPaymentId;
    }
}
