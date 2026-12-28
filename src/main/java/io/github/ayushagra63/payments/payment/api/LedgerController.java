package io.github.ayushagra63.payments.payment.api;

import io.github.ayushagra63.payments.ledger.Ledger;
import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.BalanceResponse;
import io.github.ayushagra63.payments.payment.api.PaymentDtos.LedgerEntryResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Read-only views of the ledger, always limited to the calling merchant. */
@RestController
public class LedgerController {

    private final Ledger ledger;
    private final PaymentService payments;
    private final CurrentMerchant merchant;

    public LedgerController(Ledger ledger, PaymentService payments, CurrentMerchant merchant) {
        this.ledger = ledger;
        this.payments = payments;
        this.merchant = merchant;
    }

    /** The merchant's balances per account and currency. */
    @GetMapping("/v1/ledger/balances")
    public List<BalanceResponse> balances() {
        return ledger.balances(merchant.id()).stream().map(BalanceResponse::from).toList();
    }

    /** Journal entries for one payment, oldest first. Another merchant's payment is a 404, not an empty list. */
    @GetMapping("/v1/payments/{id}/ledger")
    public List<LedgerEntryResponse> paymentLedger(@PathVariable UUID id) {
        payments.get(merchant.id(), id);
        return ledger.entriesFor(id).stream().map(LedgerEntryResponse::from).toList();
    }
}
