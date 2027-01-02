package io.github.ayushagra63.payments.fraud;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import io.github.ayushagra63.payments.common.Money;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The fraud model (written by {@code ml/train_fraud_model.py}), loaded once and run in-process with ONNX Runtime.
 *
 * <p>The graph returns the probability of fraud and each feature's contribution to the logit; contributions are
 * measured against the average training payment, so a positive one is a reason the payment looks risky.
 *
 * <p>Every check happens in the constructor: a missing, corrupt or mismatched model fails at startup, never on the
 * first payment. One instance is shared by all request threads; FraudModelTest.isSafeToShareAcrossThreads checks
 * that concurrent {@link OrtSession#run} calls return exactly the sequential results.
 */
public final class FraudModel implements AutoCloseable {

    static final String INPUT = "features";
    static final String PROBABILITY = "probability";
    static final String CONTRIBUTIONS = "contributions";

    private static final int WIDTH = FraudFeature.values().length;
    private static final String EXPECTED_FEATURES = Arrays.stream(FraudFeature.values())
            .map(FraudFeature::modelName).collect(Collectors.joining(","));

    /** Probability of fraud (0..1) and per-feature contributions, in {@link FraudFeature} order. */
    public record Score(double probability, double[] contributions) {
    }

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession.SessionOptions options;
    private final OrtSession session;
    private final String version;
    private final FraudFeature.AmountScaling amountScaling;

    public FraudModel(byte[] onnx) {
        options = new OrtSession.SessionOptions();
        OrtSession created = null;
        try {
            // A 4-feature model is microseconds of work: one thread per call avoids pool hand-offs under load.
            options.setIntraOpNumThreads(1);
            created = env.createSession(onnx, options);
            requireShape(created);
            Map<String, String> metadata = created.getMetadata().getCustomMetadata();
            String features = required(metadata, "feature_names");
            if (!features.equals(EXPECTED_FEATURES)) {
                throw new IllegalStateException("Fraud model features [" + features + "] do not match this code ["
                        + EXPECTED_FEATURES + "]");
            }
            version = required(metadata, "model_version");
            amountScaling = new FraudFeature.AmountScaling(
                    Set.of(required(metadata, "amount_currencies").split(",")),
                    parseFloat(required(metadata, "amount_log10_neutral")));
            session = created;
        } catch (OrtException | RuntimeException e) {
            closeQuietly(created);
            options.close();
            throw e instanceof IllegalStateException ise ? ise
                    : new IllegalStateException("Fraud model could not be loaded: " + e.getMessage(), e);
        }
    }

    /** Model version from the model metadata, e.g. {@code fraud-lr-v1}; stored with every score. */
    public String version() {
        return version;
    }

    /** The model input row for a payment, using this model's amount scaling. */
    public float[] features(Money amount, CardHistory history) {
        return FraudFeature.vector(amount, history, amountScaling);
    }

    /** Scores one input row. Runtime failures surface as {@link IllegalStateException}. */
    public Score score(float[] features) {
        if (features.length != WIDTH) {
            throw new IllegalArgumentException("expected " + WIDTH + " features, got " + features.length);
        }
        try (OnnxTensor input = OnnxTensor.createTensor(env, new float[][] {features});
             OrtSession.Result result = session.run(Map.of(INPUT, input))) {
            float[] probability = ((float[][]) result.get(PROBABILITY).orElseThrow().getValue())[0];
            float[] contributions = ((float[][]) result.get(CONTRIBUTIONS).orElseThrow().getValue())[0];
            double[] widened = new double[contributions.length];
            for (int i = 0; i < contributions.length; i++) {
                widened[i] = contributions[i];
            }
            return new Score(probability[0], widened);
        } catch (OrtException e) {
            throw new IllegalStateException("Fraud model failed to score: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        closeQuietly(session);
        options.close();
    }

    private static void requireShape(OrtSession s) throws OrtException {
        if (!s.getInputNames().equals(Set.of(INPUT))
                || !s.getOutputNames().containsAll(Set.of(PROBABILITY, CONTRIBUTIONS))) {
            throw new IllegalStateException("Fraud model must take '" + INPUT + "' and return '" + PROBABILITY
                    + "' and '" + CONTRIBUTIONS + "'; it has inputs " + s.getInputNames() + ", outputs "
                    + s.getOutputNames());
        }
        NodeInfo input = s.getInputInfo().get(INPUT);
        long[] shape = input.getInfo() instanceof TensorInfo t ? t.getShape() : new long[0];
        if (shape.length != 2 || shape[1] != WIDTH) {
            throw new IllegalStateException("Fraud model input must be [N," + WIDTH + "], is "
                    + Arrays.toString(shape));
        }
    }

    private static String required(Map<String, String> metadata, String key) {
        String value = metadata.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Fraud model metadata '" + key + "' is missing");
        }
        return value;
    }

    private static float parseFloat(String value) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Fraud model metadata is not a number: " + value, e);
        }
    }

    private static void closeQuietly(OrtSession s) {
        if (s == null) {
            return;
        }
        try {
            s.close();
        } catch (OrtException ignored) {
            // nothing more to do while shutting down or failing startup
        }
    }
}
