package io.github.ayushagra63.payments.payment.api;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.JournalEntry;
import io.github.ayushagra63.payments.ledger.LedgerStore;
import io.github.ayushagra63.payments.payment.domain.Payment;
import io.github.ayushagra63.payments.payment.domain.PaymentEvent;
import io.github.ayushagra63.payments.payment.domain.Refund;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Request and response bodies. Kept separate from entities so the API contract can't drift by accident. */
public final class PaymentDtos {

    private PaymentDtos() {
    }

    /** Money on the wire: {@code {"value": 1999, "currency": "USD"}} — value is in minor units. */
    public record AmountDto(
            @NotNull @Positive Long value,
            @NotBlank @Pattern(regexp = "[A-Z]{3}", message = "must be an ISO 4217 code such as USD") String currency) {

        Money toMoney() {
            return Money.of(value, currency);
        }

        static AmountDto from(Money money) {
            return money == null ? null : new AmountDto(money.minorUnits(), money.currencyCode());
        }
    }

    public record CardRequest(
            @NotBlank @Pattern(regexp = "[\\d -]{12,23}", message = "must contain only digits, spaces or dashes") String number,
            @NotNull @Min(1) @Max(12) Integer expMonth,
            @NotNull @Min(2000) @Max(2100) Integer expYear,
            @NotBlank @Pattern(regexp = "\\d{3,4}", message = "must be 3 or 4 digits") String cvc) {

        /** Records print every field by default; this one must never print the PAN or CVC. */
        @Override
        public String toString() {
            return "CardRequest[number=****, expMonth=" + expMonth + ", expYear=" + expYear + ", cvc=***]";
        }
    }

    public record CreatePaymentRequest(
            @NotNull @Valid AmountDto amount,
            @NotNull @Valid CardRequest card,
            Boolean capture,
            @Size(max = 128) String reference) {
    }

    public record CaptureRequest(@Valid AmountDto amount) {
    }

    public record RefundRequest(@Valid AmountDto amount, @Size(max = 255) String reason) {
    }

    public record CardResponse(String brand, String bin, String last4, int expMonth, int expYear) {
    }

    public record PaymentResponse(
            UUID id,
            String status,
            String reference,
            AmountDto amount,
            AmountDto authorized,
            AmountDto captured,
            AmountDto refunded,
            CardResponse card,
            String declineCode,
            String declineReason,
            Instant createdAt,
            Instant updatedAt) {

        static PaymentResponse from(Payment p) {
            var c = p.getCard();
            return new PaymentResponse(
                    p.getId(),
                    p.getStatus().name(),
                    p.getMerchantReference(),
                    AmountDto.from(p.amount()),
                    AmountDto.from(p.authorized()),
                    AmountDto.from(p.captured()),
                    AmountDto.from(p.refunded()),
                    new CardResponse(c.getBrand().name(), c.getBin(), c.getLast4(), c.getExpMonth(), c.getExpYear()),
                    p.getDeclineCode(),
                    p.getDeclineReason(),
                    p.getCreatedAt(),
                    p.getUpdatedAt());
        }
    }

    public record RefundResponse(UUID id, UUID paymentId, AmountDto amount, String reason, String paymentStatus,
                                 Instant createdAt) {

        static RefundResponse from(Refund r, String paymentStatus) {
            return new RefundResponse(r.getId(), r.getPaymentId(), AmountDto.from(r.amount()), r.getReason(),
                    paymentStatus, r.getCreatedAt());
        }
    }

    public record PaymentEventResponse(UUID id, String type, AmountDto amount, String statusAfter, String detail,
                                       Instant createdAt) {

        static PaymentEventResponse from(PaymentEvent e) {
            return new PaymentEventResponse(e.getId(), e.getType().name(), AmountDto.from(e.amount()),
                    e.getStatusAfter().name(), e.getDetail(), e.getCreatedAt());
        }
    }

    public record PostingResponse(String account, String direction, AmountDto amount) {

        static PostingResponse from(JournalEntry.Posting p) {
            return new PostingResponse(p.account().code(), p.direction().name().toLowerCase(Locale.ROOT),
                    AmountDto.from(p.amount()));
        }
    }

    public record LedgerEntryResponse(UUID id, UUID eventId, String description, List<PostingResponse> postings,
                                      Instant createdAt) {

        static LedgerEntryResponse from(JournalEntry e) {
            return new LedgerEntryResponse(e.id(), e.eventId(), e.description(),
                    e.postings().stream().map(PostingResponse::from).toList(), e.createdAt());
        }
    }

    /** A balance on the account's normal side: what is owed, not a signed debit-minus-credit number. */
    public record BalanceResponse(String account, String currency, long balance) {

        static BalanceResponse from(LedgerStore.Balance b) {
            return new BalanceResponse(b.account().code(), b.currency(), b.balanceMinor());
        }
    }
}
