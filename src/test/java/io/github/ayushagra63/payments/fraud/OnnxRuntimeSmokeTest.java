package io.github.ayushagra63.payments.fraud;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Proves ONNX Runtime loads its native library and runs a model on this JVM before any fraud code depends on it.
 * The model (written by ml/make_smoke_model.py) is a logistic regression with fixed weights that outputs both the
 * probability and the per-feature contributions, so the expected values can be computed here in closed form.
 */
class OnnxRuntimeSmokeTest {

    private static final float[] WEIGHTS = {1.5f, -2.0f, 0.5f};
    private static final float BIAS = -1.0f;

    @Test
    void scoresAModelAndReturnsPerFeatureContributions() throws Exception {
        float[][] features = {{0, 0, 0}, {2, -1, 0.5f}, {-1, 2, -0.5f}};
        OrtEnvironment env = OrtEnvironment.getEnvironment();

        try (InputStream in = getClass().getResourceAsStream("/fraud/smoke-lr.onnx");
             OrtSession session = env.createSession(in.readAllBytes(), new OrtSession.SessionOptions());
             OnnxTensor input = OnnxTensor.createTensor(env, features);
             OrtSession.Result result = session.run(Map.of("features", input))) {

            assertThat(session.getInputNames()).containsExactly("features");
            assertThat(session.getOutputNames()).containsExactly("probability", "contributions");
            float[][] probability = (float[][]) result.get("probability").orElseThrow().getValue();
            float[][] contributions = (float[][]) result.get("contributions").orElseThrow().getValue();

            for (int row = 0; row < features.length; row++) {
                double logit = BIAS;
                for (int i = 0; i < WEIGHTS.length; i++) {
                    logit += WEIGHTS[i] * features[row][i];
                    assertThat(contributions[row][i]).isCloseTo(WEIGHTS[i] * features[row][i], within(1e-6f));
                }
                assertThat((double) probability[row][0]).isCloseTo(1 / (1 + Math.exp(-logit)), within(1e-6));
            }
        }
    }
}
