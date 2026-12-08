package org.myweb.uniplace.domain.payment.domain.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Entity
@Table(name = "payment_refund")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class PaymentRefund {

    public enum RefundSt {
        requested, done, failed
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "refund_id")
    private Integer refundId;

    @Column(name = "payment_id", nullable = false)
    private Integer paymentId;

    @Column(name = "refund_price", precision = 12, scale = 0)
    private BigDecimal refundPrice;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_st")
    private RefundSt refundSt; // requested, done, failed

    @Column(name = "refund_reason", length = 255)
    private String refundReason;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @JsonIgnore
    @Column(name = "request_fingerprint", length = 64, columnDefinition = "CHAR(64)")
    private String requestFingerprint;

    @Column(name = "gateway_confirmed_at")
    private LocalDateTime gatewayConfirmedAt;

    @JsonIgnore
    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "payment_refund_item", joinColumns = @JoinColumn(name = "refund_id"))
    @MapKeyColumn(name = "order_item_id")
    @Column(name = "quantity", nullable = false)
    private Map<Integer, Integer> itemQuantities = new HashMap<>();

    public void markGatewayConfirmed(LocalDateTime confirmedAt) {
        this.gatewayConfirmedAt = confirmedAt;
    }

    public void markDone(LocalDateTime completedAt) {
        this.refundSt = RefundSt.done;
        this.completedAt = completedAt;
    }

    public void recordItemQuantities(Map<Integer, Integer> quantities) {
        itemQuantities.putAll(quantities);
    }

    public void markFailed(LocalDateTime completedAt) {
        this.refundSt = RefundSt.failed;
        this.completedAt = completedAt;
    }
}
