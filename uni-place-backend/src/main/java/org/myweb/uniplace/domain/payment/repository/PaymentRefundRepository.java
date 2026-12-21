package org.myweb.uniplace.domain.payment.repository;

import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

public interface PaymentRefundRepository extends JpaRepository<PaymentRefund, Integer> {

    List<PaymentRefund> findByPaymentId(Integer paymentId);

    Optional<PaymentRefund> findTopByPaymentIdOrderByRefundIdDesc(Integer paymentId);

    Optional<PaymentRefund> findByPaymentIdAndRefundStAndRequestFingerprintIsNotNull(
        Integer paymentId, PaymentRefund.RefundSt refundSt);

    interface ItemQuantity {
        Integer getOrderItemId();
        Long getQuantity();
    }

    @Query("""
        select key(item) as orderItemId, sum(value(item)) as quantity
        from PaymentRefund r join r.itemQuantities item
        where r.paymentId = :paymentId and r.refundSt = :state
        group by key(item)
        """)
    List<ItemQuantity> sumItemQuantities(@Param("paymentId") Integer paymentId,
                                        @Param("state") PaymentRefund.RefundSt state);

    default Map<Integer, Long> confirmedItemQuantities(Integer paymentId) {
        return sumItemQuantities(paymentId, PaymentRefund.RefundSt.done).stream()
            .collect(Collectors.toMap(ItemQuantity::getOrderItemId, ItemQuantity::getQuantity));
    }

    @Query("""
        select count(r) > 0 from PaymentRefund r
        where r.paymentId = :paymentId and r.refundSt = :state and r.itemQuantities is empty
        """)
    boolean hasRefundWithoutItems(@Param("paymentId") Integer paymentId,
                                  @Param("state") PaymentRefund.RefundSt state);

    interface ConfirmedTotal {
        Integer getPaymentId();
        BigDecimal getAmount();
    }

    @Query("""
        select r.paymentId as paymentId,
               case when count(r.refundPrice) = count(r) and min(r.refundPrice) >= 0
                    then sum(r.refundPrice) else null end as amount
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
