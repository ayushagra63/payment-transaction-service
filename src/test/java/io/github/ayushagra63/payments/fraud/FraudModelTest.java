package io.github.ayushagra63.payments.fraud;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** The trained model (src/main/resources/fraud) run through ONNX Runtime, checked against the training script. */
class FraudModelTest {

    private static final ParityFixtures PARITY = ParityFixtures.load();
    private static FraudModel model;

    @BeforeAll
    static void load() throws IOException {
        model = new FraudModel(resource("/fraud/fraud-lr-v1.onnx"));
    }

    @AfterAll
    static void close() {
        model.close();
    }

    static List<ParityFixtures.Case> cases() {
        return PARITY.cases();
    }

    @Test
    void readsItsVersionFromTheModelMetadata() {
        assertThat(model.version()).isEqualTo(PARITY.modelVersion()).isEqualTo("fraud-lr-v1");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void scoresLikeTheTrainingScript(ParityFixtures.Case c) {
        // features() uses the amount scaling read from the model itself, not the one in parity.json
        float[] row = model.features(c.amount(), c.history());
        FraudModel.Score score = model.score(row);

        // parity.json is float64 maths on float32-rounded parameters; ONNX Runtime rounds to float32 after every
        // op as well, so small differences remain — 1e-5 is a few float32 ulps at these magnitudes.
        for (int i = 0; i < row.length; i++) {
            assertThat((double) row[i]).isCloseTo(c.features()[i], within(1e-6));
            assertThat(score.contributions()[i]).isCloseTo(c.contributions()[i], within(1e-5));
        }
        assertThat(score.probability()).isCloseTo(c.probability(), within(1e-5));
    }

    @Test
    void guardCasesLandOnTheRightSideOfTheThreshold() {
        assertThat(probabilityOf("enforce_case")).isGreaterThanOrEqualTo(PARITY.declineThreshold());
        assertThat(probabilityOf("first_time_customer_2000_usd")).isLessThan(PARITY.declineThreshold());
        assertThat(probabilityOf("first_time_customer_100000_jpy")).isLessThan(PARITY.declineThreshold());
    }

    @Test
    void anUntrainedCurrencyAmountContributesNothing() {
        ParityFixtures.Case jpy = PARITY.cases().stream()
                .filter(c -> c.currency().equals("JPY")).findFirst().orElseThrow();

        FraudModel.Score score = model.score(model.features(jpy.amount(), jpy.history()));

        assertThat(score.contributions()[FraudFeature.AMOUNT_LOG10.ordinal()]).isZero();
    }

    @Test
    void isSafeToShareAcrossThreads() throws Exception {
        List<float[]> rows = IntStream.range(0, 500)
                .mapToObj(i -> new float[] {0.5f + i % 40 / 10f, i % 2, i % 7, i % 5}).toList();
        List<Double> sequential = rows.stream().map(r -> model.score(r).probability()).toList();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<List<Double>>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                futures.add(pool.submit(() -> rows.stream().map(r -> model.score(r).probability()).toList()));
            }
            for (Future<List<Double>> f : futures) {
                assertThat(f.get()).containsExactlyElementsOf(sequential);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsAWrongSizedInputRow() {
        assertThatThrownBy(() -> model.score(new float[3])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesAModelWithoutFraudMetadata() throws IOException {
        // The smoke-test model has the right input/output names but 3 features and no metadata.
        byte[] smoke = resource("/fraud/smoke-lr.onnx");

        assertThatThrownBy(() -> new FraudModel(smoke))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[N,4]");
    }

    @Test
    void refusesBytesThatAreNotAModel() {
        assertThatThrownBy(() -> new FraudModel("not a model".getBytes()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("could not be loaded");
    }

    private static double probabilityOf(String name) {
        ParityFixtures.Case c = PARITY.cases().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow();
        return model.score(model.features(c.amount(), c.history())).probability();
    }

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = FraudModelTest.class.getResourceAsStream(path)) {
            return in.readAllBytes();
        }
    }
}
