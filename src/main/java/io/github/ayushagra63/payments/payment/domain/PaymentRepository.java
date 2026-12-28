package io.github.ayushagra63.payments.payment.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /** Every lookup is scoped by merchant, so one merchant can never read another's payment. */
    Optional<Payment> findByIdAndMerchantId(UUID id, String merchantId);

    /**
     * {@code SELECT ... FOR UPDATE}: serializes concurrent follow-ups on the same payment, so two
     * simultaneous captures (or refunds) cannot both pass the amount check.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id and p.merchantId = :merchantId")
    Optional<Payment> lockByIdAndMerchantId(@Param("id") UUID id, @Param("merchantId") String merchantId);
}
