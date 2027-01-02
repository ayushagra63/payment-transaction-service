package io.github.ayushagra63.payments.fraud;

import io.github.ayushagra63.payments.common.Money;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;

/**
 * {@code src/test/resources/fraud/parity.json}, written by {@code ml/train_fraud_model.py}: raw payment inputs with
 * the features, probability and contributions the Python side computed. The Java side must reproduce them.
 */
record ParityFixtures(String modelVersion, List<String> featureNames, double declineThreshold,
                      List<String> amountCurrencies, float amountLog10Neutral, List<Case> cases) {

    record Case(String name, long amountMinor, String currency, boolean cardFirstSeen, int cardAttempts1h,
                int cardDeclines24h, double[] features, double probability, double[] contributions) {

        Money amount() {
            return Money.of(amountMinor, currency);
        }

        CardHistory history() {
            return new CardHistory(cardFirstSeen, cardAttempts1h, cardDeclines24h);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    FraudFeature.AmountScaling amountScaling() {
        return new FraudFeature.AmountScaling(Set.copyOf(amountCurrencies), amountLog10Neutral);
    }

    static ParityFixtures load() {
        try (InputStream in = ParityFixtures.class.getResourceAsStream("/fraud/parity.json")) {
            return JsonMapper.builder().build().readValue(in, ParityFixtures.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
