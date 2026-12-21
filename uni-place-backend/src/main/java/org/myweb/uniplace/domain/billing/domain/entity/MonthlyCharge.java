package org.myweb.uniplace.domain.billing.domain.entity;

import jakarta.persistence.*;
import lombok.*;
import org.myweb.uniplace.domain.contract.domain.RentDueDates;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
@Entity
@Table(
        name = "monthly_charge",
        indexes = {
                @Index(name = "ix_monthly_charge_contract", columnList = "contract_id"),
                @Index(name = "ix_monthly_charge_billing", columnList = "billing_dt")
        }
)
public class MonthlyCharge {

    public static final String ST_UNPAID = "unpaid";
    public static final String ST_PAID = "paid";
    public static final String ST_OVERDUE = "overdue";
    // Older clients submitted the display codes as charge types. Keep the original ledger values.
    public static final Set<String> RENT_TYPES = Set.of("rent", "monthly_rent", "charge");

    public static boolean isRentType(String type) {
        return type != null && RENT_TYPES.contains(type.strip().toLowerCase(Locale.ROOT));
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "charge_id")
    private Integer chargeId;

    @Column(name = "contract_id", nullable = false)
    private Integer contractId;

    @Column(name = "charge_type", nullable = false, length = 30)
    private String chargeType;

    @Column(name = "billing_dt", nullable = false, length = 7, columnDefinition = "CHAR(7)")
    private String billingDt;

    @Column(name = "price", nullable = false, precision = 12, scale = 0)
    private BigDecimal price;

    @Builder.Default
    @Column(name = "charge_st", nullable = false, length = 20)
    private String chargeSt = ST_UNPAID;

    @Column(name = "payment_id")
    private Integer paymentId;

    @Column(name = "created_at", updatable = false, nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (chargeSt == null || chargeSt.isBlank()) chargeSt = ST_UNPAID;
    }

    public void markPaid(Integer paymentId) {
        this.chargeSt = ST_PAID;
        if (paymentId != null) this.paymentId = paymentId;
    }

    public void markUnpaid() {
        this.chargeSt = ST_UNPAID;
        this.paymentId = null;
    }

    public void markOverdue() {
        this.chargeSt = ST_OVERDUE;
    }

    public LocalDate rentDueDate(Integer paymentDay) {
        if (!isRentType(chargeType) || billingDt == null) return null;
        try {
            return RentDueDates.forMonth(YearMonth.parse(billingDt), paymentDay);
        } catch (DateTimeParseException invalidMonth) {
            return null;
        }
    }
}
