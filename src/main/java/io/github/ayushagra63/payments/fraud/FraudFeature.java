package io.github.ayushagra63.payments.fraud;

import io.github.ayushagra63.payments.common.Money;

import java.util.Set;

/**
 * The model's inputs, in model input order. The definitions here must match {@code ml/train_fraud_model.py}
 * exactly; {@code src/test/resources/fraud/parity.json} (written by that script) pins them.
 */
public enum FraudFeature {

    /** log10(1 + amount in major units); the training mean for currencies the model was not trained on. */
    AMOUNT_LOG10("amount_log10"),
    /** 1 if this merchant has not seen the card before, else 0. */
    CARD_FIRST_SEEN("card_first_seen"),
    /** Earlier attempts with this card in the last hour, capped at {@link #MAX_COUNT}. */
    CARD_ATTEMPTS_1H("card_attempts_1h"),
    /** Earlier declines of this card in the last 24 hours, capped at {@link #MAX_COUNT}. */
    CARD_DECLINES_24H("card_declines_24h");

    /** Counts above this carry no extra signal and would push the model far outside its training data. */
    public static final int MAX_COUNT = 20;

    private final String modelName;

    FraudFeature(String modelName) {
        this.modelName = modelName;
    }

    /** The name used in the ONNX model metadata and in the training script. */
    public String modelName() {
        return modelName;
    }

    /**
     * How amounts are read. There is no FX conversion, so an amount only means something in a currency the model
     * was trained on; any other currency gets {@code neutralLog10} (the training mean), which contributes exactly 0.
     */
    public record AmountScaling(Set<String> currencies, float neutralLog10) {

        public AmountScaling {
            currencies = Set.copyOf(currencies);
        }
    }

    /** The model input row for one payment, in enum order. */
    public static float[] vector(Money amount, CardHistory history, AmountScaling scaling) {
        float[] row = new float[values().length];
        row[AMOUNT_LOG10.ordinal()] = scaling.currencies().contains(amount.currencyCode())
                ? (float) Math.log10(1 + amount.toMajorUnits().doubleValue())
                : scaling.neutralLog10();
        row[CARD_FIRST_SEEN.ordinal()] = history.firstSeen() ? 1f : 0f;
        row[CARD_ATTEMPTS_1H.ordinal()] = Math.min(history.attemptsLastHour(), MAX_COUNT);
        row[CARD_DECLINES_24H.ordinal()] = Math.min(history.declinesLast24h(), MAX_COUNT);
        return row;
    }
}
