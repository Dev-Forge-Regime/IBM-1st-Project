package org.myweb.uniplace.domain.payment.repository;

import jakarta.persistence.LockModeType;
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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select p from Payment p where p.userId = :userId and p.targetType = :type and p.targetId = :id
        and p.paymentSt in ('ready', 'pending', 'disputed')
        and (p.targetType <> 'monthly_charge' or p.idempotencyKey is null or p.idempotencyKey not like 'MCB:%')
        order by case when p.paymentSt = 'disputed' or p.approvalRequestedAt is not null then 0 else 1 end, p.paymentId desc limit 1
        """)
    Optional<Payment> findOpenForPreparation(@Param("userId") String userId, @Param("type") String type,
                                             @Param("id") Integer id);

    Optional<Payment> findTopByUserIdAndTargetTypeAndTargetIdAndPaymentStInOrderByPaymentIdDesc(
        String userId,
        String targetType,
        Integer targetId,
        List<String> paymentSt
    );

    @Query("""
        select count(p) > 0 from Payment p where p.targetType = 'order' and p.targetId = :orderId
        and p.paymentId <> :paymentId and p.paymentSt in ('ready', 'pending', 'paid', 'disputed')
        """)
    boolean hasOtherPaymentForOrder(@Param("orderId") Integer orderId, @Param("paymentId") Integer paymentId);

    @Query("""
        select count(p) > 0 from Payment p where p.targetType = 'order' and p.targetId = :orderId
        and (p.paymentSt = 'disputed' or (p.paymentSt = 'pending' and p.approvalRequestedAt is not null))
        """)
    boolean hasUnresolvedApprovalForOrder(@Param("orderId") Integer orderId);

    @Query("select p.paymentId from Payment p where p.paymentSt in :states order by p.paymentId")
    List<Integer> findReconcileCandidateIds(@Param("states") List<String> states, Limit limit);
}
