package org.myweb.uniplace.domain.payment.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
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

    List<Payment> findAllByPaymentStOrderByPaymentIdDesc(String paymentSt);

    Optional<Payment> findByProviderAndProviderPaymentId(String provider, String providerPaymentId);

    Optional<Payment> findByMerchantUid(String merchantUid);

    Optional<Payment> findTopByUserIdAndIdempotencyKeyOrderByPaymentIdDesc(String userId, String idempotencyKey);

    Optional<Payment> findTopByUserIdAndTargetTypeAndTargetIdAndPaymentStInOrderByPaymentIdDesc(
        String userId,
        String targetType,
        Integer targetId,
        List<String> paymentSt
    );

    List<Payment> findTop200ByPaymentStInOrderByPaymentIdAsc(List<String> paymentSt);
}
