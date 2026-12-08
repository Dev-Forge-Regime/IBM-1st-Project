package org.myweb.uniplace.domain.payment.repository;

import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface PaymentRefundRepository extends JpaRepository<PaymentRefund, Integer> {

    List<PaymentRefund> findByPaymentId(Integer paymentId);

    Optional<PaymentRefund> findTopByPaymentIdOrderByRefundIdDesc(Integer paymentId);

    List<PaymentRefund> findByPaymentIdAndRefundSt(Integer paymentId, PaymentRefund.RefundSt refundSt);

    Optional<PaymentRefund> findByPaymentIdAndRefundStAndRequestFingerprintIsNotNull(
        Integer paymentId, PaymentRefund.RefundSt refundSt);

    interface ConfirmedTotal {
        Integer getPaymentId();
        BigDecimal getAmount();
    }

    @Query("""
        select r.paymentId as paymentId,
               case when count(r.refundPrice) = count(r) then sum(r.refundPrice) else null end as amount
        from PaymentRefund r
        where r.paymentId in :ids and r.refundSt = :state
        group by r.paymentId
        """)
    List<ConfirmedTotal> findTotals(@Param("ids") List<Integer> ids, @Param("state") PaymentRefund.RefundSt state);

    @Query("""
        select coalesce(sum(r.refundPrice), 0)
        from PaymentRefund r
        where r.paymentId = :paymentId
          and r.refundSt = :refundSt
    """)
    BigDecimal sumRefundPriceByPaymentIdAndRefundSt(
        @Param("paymentId") Integer paymentId,
        @Param("refundSt") PaymentRefund.RefundSt refundSt
    );
}
