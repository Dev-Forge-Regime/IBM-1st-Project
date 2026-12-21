package org.myweb.uniplace.domain.payment.repository;

import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, Long> {

    Optional<PaymentIntent> findTopByPaymentIdOrderByPaymentIntentIdDesc(Integer paymentId);

    // Compare DATETIME to the same database clock that supplied its default.
    @Query(value = """
        select * from payment_intent
        where payment_intent_id = (select max(payment_intent_id) from payment_intent where payment_id = :id)
          and updated_at >= current_timestamp - interval 30 second
        """, nativeQuery = true)
    Optional<PaymentIntent> findRecentCheckout(@Param("id") Integer paymentId);

    // A gateway may renew the same URL. MySQL's ON UPDATE timestamp would
    // otherwise stay unchanged, causing every subsequent retry to call it again.
    @Modifying
    @Query(value = """
        update payment_intent set app_scheme_url = :url, return_url = :callback, pg_ready_json = :receipt,
            updated_at = current_timestamp
        where payment_intent_id = :id and intent_st = 'READY_OK'
        """, nativeQuery = true)
    int refreshReadyCheckout(@Param("id") Long intentId, @Param("url") String url,
                             @Param("callback") String callback, @Param("receipt") String receipt);

    List<PaymentIntent> findByPaymentIdAndIntentSt(Integer paymentId, PaymentIntentStatus intentSt);

    @Query("""
        select i.paymentId from PaymentIntent i
        where i.provider = :provider and i.providerRefId = :ref
        order by i.paymentIntentId desc limit 1
        """)
    Optional<Integer> findPaymentIdByProviderReference(@Param("provider") String provider, @Param("ref") String ref);
}
