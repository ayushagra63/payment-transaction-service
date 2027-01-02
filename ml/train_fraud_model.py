"""Trains the fraud model and writes it as ONNX, plus the parity fixtures the Java tests check against.

Standard library only (no numpy / scikit-learn): the model is a 4-feature logistic regression, so plain gradient
descent is enough, and the graph is written with the same hand-rolled protobuf encoder as the smoke model.

    python3 ml/train_fraud_model.py

Writes src/main/resources/fraud/fraud-lr-v1.onnx and src/test/resources/fraud/parity.json, prints an evaluation on a
held-out split, and EXITS NON-ZERO if a guard case fails (e.g. a clean first-time customer would be declined).
Same Python version -> same bytes (seeded `random`, fixed iteration count, no timestamps in the model).

Graph (standardising inside the graph makes each contribution "how far this feature pushes risk above an average
payment", which is what a decline reason should mean):

    features[N,4] -> Sub(mean) -> Div(std) -> Mul(w) = contributions[N,4]
                  -> ReduceSum(axis 1) -> Add(b) -> Sigmoid = probability[N,1]

The data is SYNTHETIC. It encodes two textbook fraud patterns, not real-world rates:
  * card testing  - a card already seen at the merchant, many attempts and declines in a short time, tiny amounts
  * new-card fraud - a card never seen before, large amount
A card never seen before has, by definition, no attempts or declines; the generator keeps that invariant.

Amounts are only meaningful in the currencies the model was trained on (AMOUNT_CURRENCIES). There is no FX here, and
log10(100000 JPY) would read like a USD 100 000 order, so for any other currency the amount feature is set to its
training mean: its contribution is exactly 0 and the card-history features still score. Both values travel in the
model metadata so the Java side cannot drift from them.
"""
import json
import math
import os
import random
import sys

from onnx_proto import FLOAT, INT64, f32, f_bytes, keepdims_attr, model, node, tensor, value_info

MODEL_VERSION = "fraud-lr-v1"
SEED = 20270102
FEATURES = ["amount_log10", "card_first_seen", "card_attempts_1h", "card_declines_24h"]  # == Java FraudFeature order
MAX_COUNT = 20  # == FraudFeature.MAX_COUNT: caps the counts so no single feature can saturate the sigmoid
DECLINE_THRESHOLD = 0.90  # default of payments.fraud.decline-threshold
CURRENCY_DIGITS = {"USD": 2, "JPY": 0, "BHD": 3}  # ISO 4217 minor digits, as java.util.Currency
AMOUNT_CURRENCIES = ["USD"]  # the synthetic training data is in USD
ROWS, FRAUD_RATE, ITERATIONS, LEARNING_RATE, L2 = 12_000, 0.05, 800, 0.5, 1e-3

HERE = os.path.dirname(os.path.abspath(__file__))
MODEL_OUT = os.path.join(HERE, "..", "src", "main", "resources", "fraud", f"{MODEL_VERSION}.onnx")
PARITY_OUT = os.path.join(HERE, "..", "src", "test", "resources", "fraud", "parity.json")


# --- features: the single definition Java must match (pinned by parity.json) ---------------------------------------

def feature_vector(amount_minor, currency, first_seen, attempts_1h, declines_24h, neutral_amount=None):
    if currency in AMOUNT_CURRENCIES:
        amount = math.log10(1 + amount_minor / 10 ** CURRENCY_DIGITS[currency])
    else:
        amount = neutral_amount                    # untrained currency: contributes exactly 0
    return [amount, 1.0 if first_seen else 0.0,
            float(min(attempts_1h, MAX_COUNT)), float(min(declines_24h, MAX_COUNT))]


# --- synthetic data ------------------------------------------------------------------------------------------------

def poisson(rng, lam):
    """Knuth's algorithm; fine for the small rates used here."""
    limit, k, p = math.exp(-lam), 0, 1.0
    while True:
        p *= rng.random()
        if p <= limit:
            return k
        k += 1


def usd_minor(major):
    return max(1, round(major * 100))


def legit(rng):
    everyday = rng.random() < 0.85
    amount = rng.lognormvariate(math.log(40), 0.9) if everyday else rng.lognormvariate(math.log(600), 0.8)
    if rng.random() < 0.30:                       # a customer's first payment at this merchant
        return usd_minor(amount), True, 0, 0
    attempts = poisson(rng, 0.15)                  # an occasional retry or second order
    declines = min(poisson(rng, 0.05), attempts + 1)
    return usd_minor(amount), False, attempts, declines


def fraud(rng):
    if rng.random() < 0.45:                        # card testing: seen card, bursts of small declined attempts
        attempts = 1 + poisson(rng, 5)
        return usd_minor(rng.lognormvariate(math.log(2), 0.7)), False, attempts, 1 + poisson(rng, 3)
    return usd_minor(rng.lognormvariate(math.log(700), 0.7)), True, 0, 0   # new card, big ticket


def dataset(rng, n):
    rows = []
    for _ in range(n):
        is_fraud = rng.random() < FRAUD_RATE
        amount, first_seen, attempts, declines = fraud(rng) if is_fraud else legit(rng)
        rows.append((feature_vector(amount, "USD", first_seen, attempts, declines), 1 if is_fraud else 0))
    return rows


# --- logistic regression by full-batch gradient descent ------------------------------------------------------------

def sigmoid(z):
    return 1 / (1 + math.exp(-z)) if z >= 0 else math.exp(z) / (1 + math.exp(z))


def standardiser(rows):
    n, d = len(rows), len(FEATURES)
    mean = [sum(x[j] for x, _ in rows) / n for j in range(d)]
    std = [math.sqrt(sum((x[j] - mean[j]) ** 2 for x, _ in rows) / n) or 1.0 for j in range(d)]
    return mean, std


def train(rows, mean, std):
    d = len(FEATURES)
    zs = [([(x[j] - mean[j]) / std[j] for j in range(d)], y) for x, y in rows]
    w, b, n = [0.0] * d, 0.0, len(zs)
    for _ in range(ITERATIONS):                    # fixed count, no convergence test -> reproducible
        gw, gb = [0.0] * d, 0.0
        for z, y in zs:
            err = sigmoid(b + sum(w[j] * z[j] for j in range(d))) - y
            for j in range(d):
                gw[j] += err * z[j]
            gb += err
        w = [w[j] - LEARNING_RATE * (gw[j] / n + L2 * w[j]) for j in range(d)]
        b -= LEARNING_RATE * gb / n
    return w, b


# --- scoring exactly as the ONNX graph does, with float32-rounded parameters ---------------------------------------

def make_scorer(mean, std, w, b):
    mean, std, w, b = [f32(v) for v in mean], [f32(v) for v in std], [f32(v) for v in w], f32(b)

    def score(x):
        x = [f32(v) for v in x]                    # Java passes float[]
        contributions = [w[j] * (x[j] - mean[j]) / std[j] for j in range(len(x))]
        return sigmoid(sum(contributions) + b), contributions
    return score


# --- evaluation ----------------------------------------------------------------------------------------------------

def roc_auc(scored):
    """Probability that a random fraud row scores above a random legit row (ties count half)."""
    ranked = sorted(scored)
    pos = sum(y for _, y in ranked)
    neg = len(ranked) - pos
    rank_sum, i = 0.0, 0
    while i < len(ranked):
        j = i
        while j < len(ranked) and ranked[j][0] == ranked[i][0]:
            j += 1
        rank_sum += sum(y for _, y in ranked[i:j]) * (i + j + 1) / 2
        i = j
    return (rank_sum - pos * (pos + 1) / 2) / (pos * neg)


def report(scored):
    print(f"held-out rows={len(scored)} fraud={sum(y for _, y in scored)} ROC-AUC={roc_auc(scored):.4f}")
    for t in (0.5, 0.8, 0.9, 0.95):
        tp = sum(1 for p, y in scored if p >= t and y)
        fp = sum(1 for p, y in scored if p >= t and not y)
        fn = sum(1 for p, y in scored if p < t and y)
        precision = tp / (tp + fp) if tp + fp else float("nan")
        print(f"  threshold {t:.2f}: precision={precision:.3f} recall={tp / (tp + fn):.3f} "
              f"legit declined={fp}/{sum(1 for _, y in scored if not y)}")


# --- parity cases: raw inputs -> expected features, probability, contributions -------------------------------------
# must_decline: True = guard that the score is >= threshold, False = guard that it is below, None = no guard.

CASES = [
    ("everyday_usd", 4_000, "USD", False, 0, 0, False),
    ("first_time_customer_2000_usd", 200_000, "USD", True, 0, 0, False),
    ("first_time_customer_100000_jpy", 100_000, "JPY", True, 0, 0, False),
    ("three_digit_currency_bhd", 12_345, "BHD", False, 1, 0, None),
    ("one_retry_after_a_decline", 5_000, "USD", False, 1, 1, False),
    # The enforcement integration test rebuilds exactly this history: 4 declined attempts in the last hour.
    ("enforce_case", 100, "USD", False, 4, 4, True),
    ("counts_above_cap", 100, "USD", False, 35, 27, True),
]


def main():
    rng = random.Random(SEED)
    rows = dataset(rng, ROWS)
    split = int(len(rows) * 0.8)
    train_rows, held_out = rows[:split], rows[split:]

    mean, std = standardiser(train_rows)
    w, b = train(train_rows, mean, std)
    score = make_scorer(mean, std, w, b)

    print(f"{MODEL_VERSION}: seed={SEED} rows={ROWS} iterations={ITERATIONS}")
    for name, m, s, wj in zip(FEATURES, mean, std, w):
        print(f"  {name:18s} mean={m:8.4f} std={s:8.4f} weight={wj:+.4f}")
    print(f"  bias={b:+.4f}")
    report([(score(x)[0], y) for x, y in held_out])

    neutral_amount = f32(mean[0])
    cases, failures = [], []
    for name, minor, currency, first_seen, attempts, declines, must_decline in CASES:
        x = feature_vector(minor, currency, first_seen, attempts, declines, neutral_amount)
        p, contributions = score(x)
        print(f"  case {name:32s} p={p:.4f}")
        if must_decline is not None and (p >= DECLINE_THRESHOLD) != must_decline:
            failures.append(f"{name}: p={p:.4f}, expected {'>=' if must_decline else '<'} {DECLINE_THRESHOLD}")
        cases.append({"name": name, "amountMinor": minor, "currency": currency, "cardFirstSeen": first_seen,
                      "cardAttempts1h": attempts, "cardDeclines24h": declines,
                      "features": x, "probability": p, "contributions": contributions})
    if failures:
        sys.exit("GUARD CASES FAILED - model not written:\n  " + "\n  ".join(failures))

    d = len(FEATURES)
    graph = (
        f_bytes(1, node("Sub", ["features", "mean"], ["centered"]))
        + f_bytes(1, node("Div", ["centered", "std"], ["standardized"]))
        + f_bytes(1, node("Mul", ["standardized", "w"], ["contributions"]))
        + f_bytes(1, node("ReduceSum", ["contributions", "axes"], ["dot"], keepdims_attr()))
        + f_bytes(1, node("Add", ["dot", "b"], ["logit"]))
        + f_bytes(1, node("Sigmoid", ["logit"], ["probability"]))
        + f_bytes(2, "fraud_lr_with_reasons")
        + f_bytes(5, tensor("mean", FLOAT, [d], mean))
        + f_bytes(5, tensor("std", FLOAT, [d], std))
        + f_bytes(5, tensor("w", FLOAT, [d], w))
        + f_bytes(5, tensor("b", FLOAT, [1], [b]))
        + f_bytes(5, tensor("axes", INT64, [1], [1]))
        + f_bytes(11, value_info("features", ["N", d]))
        + f_bytes(12, value_info("probability", ["N", 1]))
        + f_bytes(12, value_info("contributions", ["N", d]))
    )
    metadata = [("model_version", MODEL_VERSION), ("feature_names", ",".join(FEATURES)),
                ("amount_currencies", ",".join(AMOUNT_CURRENCIES)), ("amount_log10_neutral", repr(neutral_amount)),
                ("training_seed", str(SEED))]
    onnx = model("payment-transaction-service", graph, metadata)

    with open(MODEL_OUT, "wb") as f:
        f.write(onnx)
    with open(PARITY_OUT, "w") as f:
        json.dump({"modelVersion": MODEL_VERSION, "featureNames": FEATURES, "declineThreshold": DECLINE_THRESHOLD,
                   "amountCurrencies": AMOUNT_CURRENCIES, "amountLog10Neutral": neutral_amount, "cases": cases}, f, indent=2)
        f.write("\n")
    print(f"wrote {os.path.relpath(MODEL_OUT)} ({len(onnx)} bytes) and {os.path.relpath(PARITY_OUT)}")


if __name__ == "__main__":
    main()
