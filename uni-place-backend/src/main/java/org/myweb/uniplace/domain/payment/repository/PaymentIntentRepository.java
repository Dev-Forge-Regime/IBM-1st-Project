package org.myweb.uniplace.domain.payment.repository;

import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, Long> {

    Optional<PaymentIntent> findTopByPaymentIdOrderByPaymentIntentIdDesc(Integer paymentId);

    // Compare DATETIME to the same database clock that supplied its default.
    @Query(value = """
        select * from payment_intent
        where payment_id = :id and created_at >= current_timestamp - interval 30 second
        order by payment_intent_id desc limit 1
        """, nativeQuery = true)
    Optional<PaymentIntent> findRecentCheckout(@Param("id") Integer paymentId);

    List<PaymentIntent> findByPaymentIdAndIntentSt(Integer paymentId, PaymentIntentStatus intentSt);

    @Query("""
        select i.paymentId from PaymentIntent i
        where i.provider = :provider and i.providerRefId = :ref
        order by i.paymentIntentId desc limit 1
        """)
    Optional<Integer> findPaymentIdByProviderReference(@Param("provider") String provider, @Param("ref") String ref);
}
