package org.myweb.uniplace.domain.payment.repository;

import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Integer> {

    List<Payment> findAllByUserIdOrderByPaymentIdDesc(String userId);

    Optional<Payment> findByPaymentIdAndUserId(Integer paymentId, String userId);

    @Query("""
        select p from Payment p
        where p.userId = :userId
          and (:status is null or p.paymentSt = :status)
          and (:targetType is null or p.targetType = :targetType)
          and (:fromDate is null or coalesce(p.paidAt, p.createdAt) >= :fromDate)
          and (:untilDate is null or coalesce(p.paidAt, p.createdAt) < :untilDate)
        order by p.paymentId desc
        """)
    Page<Payment> findOwnedHistory(@Param("userId") String userId, @Param("status") String status,
                                   @Param("targetType") String targetType,
                                   @Param("fromDate") LocalDateTime fromDate,
                                   @Param("untilDate") LocalDateTime untilDate, Pageable pageable);

    interface CurrencyTotal {
        String getCurrency();
        BigDecimal getCaptured();
        BigDecimal getRefunded();
        long getUnresolvedCount();
    }

    // Group a payment's refunds before summing its capture. Never offset an invalid
    // refund on one payment with a valid balance on another payment.
    @Query(value = """
        select m.currency as currency, sum(m.captured) as captured,
               case when count(m.refunded) = count(*) then sum(m.refunded) end as refunded,
               count(*) - count(m.refunded) as unresolvedCount
        from (
            select p.payment_id, p.currency, p.captured_price as captured,
                   case
                       when p.captured_price < 0 then null
                       when count(r.refund_id) = 0 then
                           case when p.payment_st in ('cancelled', 'disputed') then null else 0 end
                       when count(r.refund_price) <> count(r.refund_id)
                           or min(r.refund_price) < 0 or sum(r.refund_price) > p.captured_price then null
                       else sum(r.refund_price)
                   end as refunded
            from payment p
            left join payment_refund r on r.payment_id = p.payment_id and r.refund_st = 'done'
            where p.user_id = :userId
              and (:targetType is null or p.target_type = :targetType)
              and coalesce(p.paid_at, p.created_at) >= :fromDate
              and coalesce(p.paid_at, p.created_at) < :untilDate
            group by p.payment_id, p.currency, p.captured_price, p.payment_st
        ) m
        group by m.currency order by m.currency
        """, nativeQuery = true)
    List<CurrencyTotal> sumOwnedMonth(@Param("userId") String userId, @Param("targetType") String targetType,
                                      @Param("fromDate") LocalDateTime fromDate,
                                      @Param("untilDate") LocalDateTime untilDate);

    @Query("""
        select p from Payment p where p.userId = :userId and p.targetType = :target
        and (p.paymentSt = 'disputed' or (p.paymentSt = 'pending' and p.approvalRequestedAt is not null))
        """)
    List<Payment> findUnderReview(@Param("userId") String userId, @Param("target") String target);

    List<Payment> findAllByPaymentStOrderByPaymentIdDesc(String paymentSt);

    Optional<Payment> findByProviderAndProviderPaymentId(String provider, String providerPaymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.paymentId = :id")
    Optional<Payment> findForUpdateById(@Param("id") Integer id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Payment> findByMerchantUidAndProvider(String merchantUid, String provider);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Payment> findTopByUserIdAndIdempotencyKeyOrderByPaymentIdDesc(String userId, String idempotencyKey);

    Optional<Payment> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select p from Payment p where p.userId = :userId and p.provider = :provider
        and p.targetType = 'monthly_charge' and p.targetId in :ids and p.idempotencyKey like 'MCB:%'
        order by p.paymentId desc
        """)
    List<Payment> lockMonthlyBatches(@Param("userId") String userId, @Param("provider") String provider,
                                     @Param("ids") List<Integer> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select p from Payment p where p.userId = :userId and p.targetType = :type and p.targetId = :id
        and p.paymentSt in ('ready', 'pending', 'disputed')
        and (:type <> 'monthly_charge' or p.idempotencyKey is null or p.idempotencyKey not like 'MCB:%')
        order by case when p.paymentSt = 'disputed' or p.approvalRequestedAt is not null then 0 else 1 end, p.paymentId desc limit 1
        """)
    Optional<Payment> findOpenForPreparation(@Param("userId") String userId, @Param("type") String type,
                                             @Param("id") Integer id);

    // An unresolved approval takes precedence over a later checkout that has only been prepared.
    String ORDER_PAYMENT_PRIORITY = """
        order by case when p.paymentSt = 'paid' then 0
                      when p.paymentSt in ('pending', 'disputed')
                        or (p.paymentSt = 'ready' and p.approvalRequestedAt is not null) then 1
                      else 2 end, p.paymentId desc
        """;

    @Query("""
        select p from Payment p join Order o on o.orderId = p.targetId and o.user.userId = p.userId
        where o.orderId in :ids and p.targetType = 'order'
          and (o.paymentId is null or o.paymentId = p.paymentId)
        """ + ORDER_PAYMENT_PRIORITY)
    List<Payment> findOrderPayments(@Param("ids") List<Integer> ids);

    @Query("""
        select p from Payment p where p.userId = :userId and p.targetType = 'order' and p.targetId = :orderId
        """ + ORDER_PAYMENT_PRIORITY + " limit 1")
    Optional<Payment> findOrderPayment(@Param("userId") String userId, @Param("orderId") Integer orderId);

    @Query("""
        select count(p) > 0 from Payment p where p.targetType = 'order' and p.targetId = :orderId
        and p.paymentId <> :paymentId and p.paymentSt in ('ready', 'pending', 'paid', 'disputed')
        """)
    boolean hasOtherPaymentForOrder(@Param("orderId") Integer orderId, @Param("paymentId") Integer paymentId);

    @Query("""
        select count(p) > 0 from Payment p where p.targetType = 'order' and p.targetId = :orderId
        and (p.paymentSt in ('paid', 'disputed', 'pending') or (p.paymentSt = 'ready' and p.approvalRequestedAt is not null))
        """)
    boolean hasUnresolvedApprovalForOrder(@Param("orderId") Integer orderId);

    @Query("select coalesce(max(p.paymentId), 0) from Payment p")
    int highestPaymentId();

    @Query("""
        select p.paymentId from Payment p
        where p.paymentSt in :states and p.paymentId > :afterId and p.paymentId <= :throughId
        order by p.paymentId
        """)
    List<Integer> findReconcileCandidateIds(@Param("states") List<String> states, @Param("afterId") int afterId,
                                            @Param("throughId") int throughId, Limit limit);
}
