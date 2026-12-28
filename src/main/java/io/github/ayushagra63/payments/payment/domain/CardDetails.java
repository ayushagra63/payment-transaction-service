package io.github.ayushagra63.payments.payment.domain;

import io.github.ayushagra63.payments.payment.card.CardBrand;
import io.github.ayushagra63.payments.payment.card.CardData;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/** The only card fields we persist: brand, BIN, last four and expiry. Never the PAN or CVC. */
@Embeddable
public class CardDetails {

    @Enumerated(EnumType.STRING)
    @Column(name = "card_brand", nullable = false)
    private CardBrand brand;

    @Column(name = "card_bin", nullable = false)
    private String bin;

    @Column(name = "card_last4", nullable = false)
    private String last4;

    @Column(name = "card_exp_month", nullable = false)
    private int expMonth;

    @Column(name = "card_exp_year", nullable = false)
    private int expYear;

    protected CardDetails() {
    }

    public static CardDetails from(CardData card) {
        CardDetails d = new CardDetails();
        d.brand = card.number().brand();
        d.bin = card.number().bin();
        d.last4 = card.number().last4();
        d.expMonth = card.expiry().getMonthValue();
        d.expYear = card.expiry().getYear();
        return d;
    }

    public CardBrand getBrand() {
        return brand;
    }

    public String getBin() {
        return bin;
    }

    public String getLast4() {
        return last4;
    }

    public int getExpMonth() {
        return expMonth;
    }

    public int getExpYear() {
        return expYear;
    }
}
