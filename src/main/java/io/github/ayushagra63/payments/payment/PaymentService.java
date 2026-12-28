package io.github.ayushagra63.payments.payment;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.JournalEntry;
import io.github.ayushagra63.payments.ledger.Ledger;
import io.github.ayushagra63.payments.outbox.Outbox;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerException;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerGateway;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerGateway.AcquirerResult;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerUnavailableException;
import io.github.ayushagra63.payments.payment.acquirer.ResponseCode;
import io.github.ayushagra63.payments.payment.card.CardData;
import io.github.ayushagra63.payments.payment.domain.CardDetails;
import io.github.ayushagra63.payments.payment.domain.Payment;
import io.github.ayushagra63.payments.payment.domain.PaymentEvent;
import io.github.ayushagra63.payments.payment.domain.PaymentEventRepository;
import io.github.ayushagra63.payments.payment.domain.PaymentNotFoundException;
import io.github.ayushagra63.payments.payment.domain.PaymentRepository;
import io.github.ayushagra63.payments.payment.domain.PaymentStatus;
import io.github.ayushagra63.payments.payment.domain.Refund;
import io.github.ayushagra63.payments.payment.domain.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/**
 * Orchestrates payment operations.
 *
 * <h2>Why authorization uses two short transactions</h2>
 * Holding a database transaction open while waiting on a network call ties up a connection for the
 * whole round trip. So authorization (1) commits a PENDING row, (2) calls the acquirer with no
 * transaction open, then (3) records the outcome in a second transaction. If the process dies
 * between (1) and (3), the PENDING row is the evidence a recovery job needs.
 *
 * <h2>Why follow-ups lock the row instead</h2>
 * Capture, void and refund act on an existing payment and must be serialized — two concurrent
 * refunds must not both pass the "amount ≤ refundable" check. They take a row lock
 * ({@code SELECT ... FOR UPDATE}) for the duration, bounded by the acquirer timeout.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final PaymentEventRepository events;
    private final AcquirerGateway acquirer;
    private final Outbox outbox;
    private final Ledger ledger;
    private final TransactionTemplate tx;
    private final Clock clock;

    public PaymentService(PaymentRepository payments, RefundRepository refunds, PaymentEventRepository events,
                          AcquirerGateway acquirer, Outbox outbox, Ledger ledger, TransactionTemplate tx,
                          Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.events = events;
        this.acquirer = acquirer;
        this.outbox = outbox;
        this.ledger = ledger;
        this.tx = tx;
        this.clock = clock;
    }

    public record AuthorizeCommand(String merchantId, String merchantReference, Money amount, CardData card,
                                   boolean autoCapture) {
    }

    public Payment authorize(AuthorizeCommand cmd) {
        Payment pending = tx.execute(status -> {
            Payment p = Payment.pending(cmd.merchantId(), cmd.merchantReference(), cmd.amount(),
                    CardDetails.from(cmd.card()), clock.instant());
            payments.save(p);
            record(p, PaymentEvent.Type.AUTHORIZATION_REQUESTED, cmd.amount(), null);
            return p;
        });

        AcquirerResult result = callAcquirerForAuthorization(pending.getId(), cmd);

        Payment outcome = tx.execute(status -> {
            Payment p = payments.findById(pending.getId()).orElseThrow();
            ResponseCode code = result.responseCode();
            if (code.approved()) {
                p.markAuthorized(result.acquirerReference(), clock.instant());
                record(p, PaymentEvent.Type.AUTHORIZED, p.authorized(), null);
            } else if (code.retryable()) {
                p.markFailed(code.code(), code.description(), clock.instant());
                record(p, PaymentEvent.Type.FAILED, null, code.code() + " " + code.description());
            } else {
                p.markDeclined(code.code(), code.description(), clock.instant());
                record(p, PaymentEvent.Type.DECLINED, null, code.code() + " " + code.description());
            }
            return p;
        });

        if (cmd.autoCapture() && outcome.getStatus() == PaymentStatus.AUTHORIZED) {
            // Explicit transaction: calling this.capture() would bypass the @Transactional proxy.
            return tx.execute(status -> captureLocked(cmd.merchantId(), outcome.getId(), null));
        }
        return outcome;
    }

    private AcquirerResult callAcquirerForAuthorization(UUID paymentId, AuthorizeCommand cmd) {
        try {
            return acquirer.authorize(paymentId, cmd.amount(), cmd.card());
        } catch (AcquirerUnavailableException e) {
            if (e.reason() == AcquirerUnavailableException.Reason.CIRCUIT_OPEN) {
                // Never reached the network: we know nothing was authorized.
                log.warn("Acquirer circuit open; failing payment {} without calling it", paymentId);
                return new AcquirerResult(ResponseCode.ISSUER_UNAVAILABLE, null);
            }
            return unknownOutcome(paymentId, e);
        } catch (RuntimeException e) {
            return unknownOutcome(paymentId, e);
        }
    }

    private AcquirerResult unknownOutcome(UUID paymentId, RuntimeException e) {
        // Unknown outcome from the network is treated as a soft failure. A production system
        // would also query the network (or auto-reverse) to make sure no hold was placed.
        log.warn("Acquirer authorization failed for payment {}", paymentId, e);
        return new AcquirerResult(ResponseCode.SYSTEM_MALFUNCTION, null);
    }

    @Transactional
    public Payment capture(String merchantId, UUID paymentId, Money requested) {
        return captureLocked(merchantId, paymentId, requested);
    }

    /** Must run inside a transaction: takes the row lock for the payment. */
    private Payment captureLocked(String merchantId, UUID paymentId, Money requested) {
        Payment p = lock(merchantId, paymentId);
        Money amount = p.checkCapture(requested);
        AcquirerResult result = acquirer.capture(p.getAcquirerReference(), amount);
        if (!result.approved()) {
            throw new AcquirerException("capture", result.responseCode());
        }
        p.applyCapture(amount, clock.instant());
        record(p, PaymentEvent.Type.CAPTURED, amount, null);
        return p;
    }

    @Transactional
    public Payment voidAuthorization(String merchantId, UUID paymentId) {
        Payment p = lock(merchantId, paymentId);
        p.checkVoid();
        AcquirerResult result = acquirer.voidAuthorization(p.getAcquirerReference());
        if (!result.approved()) {
            throw new AcquirerException("void", result.responseCode());
        }
        p.applyVoid(clock.instant());
        record(p, PaymentEvent.Type.VOIDED, p.authorized(), null);
        return p;
    }

    public record RefundResult(Payment payment, Refund refund) {
    }

    @Transactional
    public RefundResult refund(String merchantId, UUID paymentId, Money requested, String reason) {
        Payment p = lock(merchantId, paymentId);
        Money amount = p.checkRefund(requested);
        AcquirerResult result = acquirer.refund(p.getAcquirerReference(), amount);
        if (!result.approved()) {
            throw new AcquirerException("refund", result.responseCode());
        }
        p.applyRefund(amount, clock.instant());
        Refund refund = refunds.save(Refund.succeeded(p.getId(), amount, reason, result.acquirerReference(), clock.instant()));
        record(p, PaymentEvent.Type.REFUNDED, amount, reason);
        return new RefundResult(p, refund);
    }

    @Transactional(readOnly = true)
    public Payment get(String merchantId, UUID paymentId) {
        return payments.findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    @Transactional(readOnly = true)
    public List<PaymentEvent> history(String merchantId, UUID paymentId) {
        get(merchantId, paymentId);
        return events.findByPaymentIdOrderByCreatedAtAscIdAsc(paymentId);
    }

    @Transactional(readOnly = true)
    public List<Refund> refundsOf(String merchantId, UUID paymentId) {
        get(merchantId, paymentId);
        return refunds.findByPaymentIdOrderByCreatedAtAsc(paymentId);
    }

    private Payment lock(String merchantId, UUID paymentId) {
        return payments.lockByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    /**
     * Writes the audit row and, in the same transaction, the ledger entry for any money it moved and the outbox
     * row that will publish it. Every caller is already inside a transaction; {@link Outbox#append} and the
     * {@link Ledger} refuse to run outside one.
     */
    private void record(Payment p, PaymentEvent.Type type, Money amount, String detail) {
        // Flush, not just save: the ledger writes with plain JDBC and has foreign keys to this event and payment,
        // which JPA would otherwise keep in memory until commit.
        PaymentEvent event = events.saveAndFlush(PaymentEvent.of(p, type, amount, detail, clock.instant()));
        // A switch expression must cover every type, so a new event type does not compile until someone
        // decides whether it moves money.
        JournalEntry posted = switch (type) {
            case CAPTURED -> ledger.recordCapture(event.getId(), p.getId(), p.getMerchantId(), amount,
                    event.getCreatedAt());
            case REFUNDED -> ledger.recordRefund(event.getId(), p.getId(), p.getMerchantId(), amount,
                    event.getCreatedAt());
            // An authorization only places a hold and a void releases it: no money moved, nothing to post.
            case AUTHORIZATION_REQUESTED, AUTHORIZED, DECLINED, FAILED, VOIDED -> null;
        };
        outbox.append(event.getId(), p.getId(), PaymentEventData.typeOf(type), PaymentEventData.of(p, event),
                event.getCreatedAt());
    }
}
