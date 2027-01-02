package io.github.ayushagra63.payments.fraud;

import io.github.ayushagra63.payments.common.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Plain Java (no ONNX Runtime): the Java feature code computes exactly what the training script computed. */
class FraudFeaturesTest {

    private static final ParityFixtures PARITY = ParityFixtures.load();
    private static final FraudFeature.AmountScaling USD_ONLY = new FraudFeature.AmountScaling(Set.of("USD"), 1.5f);

    static List<ParityFixtures.Case> cases() {
        return PARITY.cases();
    }

    @Test
    void featureOrderMatchesTheTrainingScript() {
        assertThat(Arrays.stream(FraudFeature.values()).map(FraudFeature::modelName))
                .containsExactlyElementsOf(PARITY.featureNames());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void matchesTheTrainingScript(ParityFixtures.Case c) {
        float[] row = FraudFeature.vector(c.amount(), c.history(), PARITY.amountScaling());

        for (int i = 0; i < row.length; i++) {
            assertThat((double) row[i]).as(FraudFeature.values()[i].name()).isCloseTo(c.features()[i], within(1e-6));
        }
    }

    @Test
    void readsAmountsInMajorUnitsOfTheirCurrency() {
        var history = new CardHistory(false, 0, 0);
        var scaling = new FraudFeature.AmountScaling(Set.of("USD", "JPY", "BHD"), 0f);

        assertThat(FraudFeature.vector(Money.of(99_900, "USD"), history, scaling)[0]).isCloseTo(3f, within(1e-6f));
        assertThat(FraudFeature.vector(Money.of(999, "JPY"), history, scaling)[0]).isCloseTo(3f, within(1e-6f));
        assertThat(FraudFeature.vector(Money.of(999_000, "BHD"), history, scaling)[0]).isCloseTo(3f, within(1e-6f));
    }

    @Test
    void anUntrainedCurrencyGetsTheNeutralAmountWhateverItsSize() {
        var history = new CardHistory(true, 0, 0);

        assertThat(FraudFeature.vector(Money.of(1, "JPY"), history, USD_ONLY)[0]).isEqualTo(1.5f);
        assertThat(FraudFeature.vector(Money.of(999_999_999, "JPY"), history, USD_ONLY)[0]).isEqualTo(1.5f);
    }

    @Test
    void capsCountsAtMaxCount() {
        float[] row = FraudFeature.vector(Money.of(100, "USD"), new CardHistory(false, 500, 21), USD_ONLY);

        assertThat(row[FraudFeature.CARD_ATTEMPTS_1H.ordinal()]).isEqualTo(FraudFeature.MAX_COUNT);
        assertThat(row[FraudFeature.CARD_DECLINES_24H.ordinal()]).isEqualTo(FraudFeature.MAX_COUNT);
    }

    @Test
    void rejectsImpossibleHistories() {
        assertThatThrownBy(() -> new CardHistory(false, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardHistory(false, 0, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardHistory(true, 1, 0)).hasMessageContaining("first-seen");
        assertThatThrownBy(() -> new CardHistory(true, 0, 1)).hasMessageContaining("first-seen");
    }
}
