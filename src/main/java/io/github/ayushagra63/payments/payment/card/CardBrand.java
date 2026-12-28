package io.github.ayushagra63.payments.payment.card;

/** Card network, detected from the leading digits (the BIN / IIN range). */
public enum CardBrand {
    VISA,
    MASTERCARD,
    AMEX,
    DISCOVER,
    RUPAY,
    UNKNOWN;

    static CardBrand detect(String digits) {
        int prefix2 = Integer.parseInt(digits.substring(0, 2));
        int prefix4 = Integer.parseInt(digits.substring(0, 4));
        int prefix6 = Integer.parseInt(digits.substring(0, 6));

        if (digits.charAt(0) == '4') {
            return VISA;
        }
        if ((prefix2 >= 51 && prefix2 <= 55) || (prefix4 >= 2221 && prefix4 <= 2720)) {
            return MASTERCARD;
        }
        if (prefix2 == 34 || prefix2 == 37) {
            return AMEX;
        }
        if ((prefix6 >= 508500 && prefix6 <= 508999) || (prefix6 >= 606985 && prefix6 <= 607984)
                || (prefix6 >= 608001 && prefix6 <= 608500) || (prefix6 >= 652150 && prefix6 <= 653149)) {
            return RUPAY;
        }
        if (prefix4 == 6011 || prefix2 == 65 || (prefix6 >= 644000 && prefix6 <= 649999)) {
            return DISCOVER;
        }
        return UNKNOWN;
    }
}
