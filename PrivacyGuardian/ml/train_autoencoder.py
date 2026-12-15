"""
Trains the behaviour autoencoder (12 -> 8 -> 4 -> 8 -> 12), evaluates it against the statistical detector
on a labelled SIMULATED test set, and exports:

  app/src/main/assets/ml/behaviour_autoencoder.tflite   LiteRT model
  app/src/main/assets/ml/behaviour_autoencoder.json     metadata (schema, normalisation, threshold, metrics)
  app/src/androidTest/assets/ml/golden_cases.json       parity cases for the on-device test

Usage (from the PrivacyGuardian folder):
  ml\\.venv\\Scripts\\python.exe ml\\train_autoencoder.py

Fully reproducible: fixed seeds for data, TensorFlow and NumPy.
"""

import json
import os
import platform
import random
import sys
from datetime import date

import numpy as np

os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "2")
import tensorflow as tf  # noqa: E402

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import feature_spec as fs  # noqa: E402
import simulate as sim  # noqa: E402

SEED = 20261211
MODEL_VERSION = "ae-v1-sim"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "ml")
TEST_ASSETS = os.path.join(ROOT, "app", "src", "androidTest", "assets", "ml")


def set_seeds():
    random.seed(SEED)
    np.random.seed(SEED)
    tf.random.set_seed(SEED)
    tf.keras.utils.set_random_seed(SEED)


def build_model() -> tf.keras.Model:
    inputs = tf.keras.Input(shape=(fs.N,), name="features")
    h = tf.keras.layers.Dense(8, activation="relu", name="enc1")(inputs)
    z = tf.keras.layers.Dense(4, activation="relu", name="code")(h)
    h = tf.keras.layers.Dense(8, activation="relu", name="dec1")(z)
    outputs = tf.keras.layers.Dense(fs.N, activation="linear", name="reconstruction")(h)
    return tf.keras.Model(inputs, outputs, name="behaviour_autoencoder")


def masked_errors(x, m, recon):
    """Mean squared error over available features only (same formula as the app)."""
    return np.sum(m * (x - recon) ** 2, axis=1) / np.maximum(np.sum(m, axis=1), 1.0)


def metrics(labels, preds):
    labels = np.asarray(labels, dtype=bool)
    preds = np.asarray(preds, dtype=bool)
    tp = int(np.sum(labels & preds)); fp = int(np.sum(~labels & preds))
    fn = int(np.sum(labels & ~preds)); tn = int(np.sum(~labels & ~preds))
    precision = tp / (tp + fp) if tp + fp else 0.0
    recall = tp / (tp + fn) if tp + fn else 0.0
    f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0.0
    fpr = fp / (fp + tn) if fp + tn else 0.0
    return {"tp": tp, "fp": fp, "fn": fn, "tn": tn, "precision": round(precision, 4),
            "recall": round(recall, 4), "f1": round(f1, 4), "false_positive_rate": round(fpr, 4)}


def main():
    set_seeds()
    print(f"TensorFlow {tf.__version__}, NumPy {np.__version__}")

    # 1. Data (all SIMULATED). Separate seeds -> disjoint simulated apps for train / validation / test.
    x_train, m_train = sim.build_normal_set(SEED + 1, n_apps=500)
    x_val, m_val = sim.build_normal_set(SEED + 2, n_apps=120)
    test = sim.build_test_set(SEED + 3, n_apps=300)
    print(f"train {len(x_train)} normal app-days, validation {len(x_val)}, test {len(test)} labelled cases")

    # 2. Train on normal behaviour only.
    model = build_model()
    model.compile(optimizer=tf.keras.optimizers.Adam(1e-3), loss="mse")
    model.fit(
        x_train, x_train, validation_data=(x_val, x_val), epochs=40, batch_size=256, shuffle=True, verbose=2,
        callbacks=[tf.keras.callbacks.EarlyStopping(patience=5, restore_best_weights=True)],
    )

    # 3. Threshold = 99th percentile of validation reconstruction error (normal data only).
    val_err = masked_errors(x_val, m_val, model.predict(x_val, verbose=0))
    threshold = float(np.percentile(val_err, 99.0))
    print(f"threshold (p99 validation error) = {threshold:.6f}")

    # 4. Evaluate on the labelled simulated test set: ML vs statistical vs combined (either flags).
    x_test = np.array([c["x"] for c in test]); m_test = np.array([c["m"] for c in test])
    test_err = masked_errors(x_test, m_test, model.predict(x_test, verbose=0))
    labels = [c["label"] for c in test]
    ml_pred = test_err > threshold
    stat_pred = np.array([sim.statistical_flag(c["vector"], c["stats"]) for c in test])
    # What the app actually alerts on: ML above threshold AND at least one scored feature increased by its
    # minimum absolute amount (the same guard the statistical detector uses).
    guard = np.array([sim.meaningful_increase(c["vector"], c["stats"]) for c in test])
    app_pred = ml_pred & guard
    evaluation = {
        "dataset": "SIMULATED_TEST (synthetic app-days, see ml/simulate.py) - not real device data",
        "cases": len(test),
        "ml_app_rule": metrics(labels, app_pred),
        "ml_autoencoder": metrics(labels, ml_pred),
        "statistical_zscore": metrics(labels, stat_pred),
        "combined_either": metrics(labels, ml_pred | stat_pred),
        "app_rule_false_positives_by_benign_kind": {
            k: int(np.sum([(p and c["kind"] == k) for p, c in zip(app_pred, test)])) for k in ["normal"] + sim.BENIGN_KINDS
        },
        "app_rule_recall_by_anomaly_kind": {
            k: round(float(np.mean([p for p, c in zip(app_pred, test) if c["kind"] == k])), 4)
            for k in sim.ANOMALY_KINDS if any(c["kind"] == k for c in test)
        },
        "benign_case_counts": {k: int(sum(c["kind"] == k for c in test)) for k in ["normal"] + sim.BENIGN_KINDS},
    }
    print(json.dumps(evaluation, indent=2))

    # 5. Export to LiteRT (.tflite) and check the exported model gives the same output as Keras.
    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    tflite_model = converter.convert()
    os.makedirs(ASSETS, exist_ok=True)
    with open(os.path.join(ASSETS, "behaviour_autoencoder.tflite"), "wb") as f:
        f.write(tflite_model)
    interpreter = tf.lite.Interpreter(model_content=tflite_model)
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]; out = interpreter.get_output_details()[0]

    def run_tflite(x):
        interpreter.set_tensor(inp["index"], x.reshape(1, fs.N).astype(np.float32))
        interpreter.invoke()
        return interpreter.get_tensor(out["index"])[0]

    keras_out = model.predict(x_test[:50], verbose=0)
    tflite_out = np.array([run_tflite(x) for x in x_test[:50]])
    max_diff = float(np.max(np.abs(keras_out - tflite_out)))
    print(f"Keras vs LiteRT max abs difference on 50 cases: {max_diff:.2e}")
    assert max_diff < 1e-4, "exported model does not match the trained model"

    # 6. Metadata the app validates before using the model.
    metadata = {
        "model_version": MODEL_VERSION,
        "architecture": "dense autoencoder 12-8-4-8-12 (relu, linear output)",
        "feature_schema_version": fs.SCHEMA_VERSION,
        "feature_names": fs.NAMES,
        "std_floors": fs.STD_FLOORS,
        "clip_low": fs.CLIP_LOW, "clip_high": fs.CLIP_HIGH, "input_scale": fs.INPUT_SCALE,
        "threshold": threshold,
        "threshold_rule": "99th percentile of masked reconstruction MSE on simulated normal validation days",
        "training": {
            "data": "SIMULATED (ml/simulate.py)", "seed": SEED, "train_samples": int(len(x_train)),
            "validation_samples": int(len(x_val)), "trained_on": date.today().isoformat(),
            "tensorflow": tf.__version__, "python": platform.python_version(),
        },
        "evaluation": evaluation,
        "tflite_bytes": len(tflite_model),
    }
    with open(os.path.join(ASSETS, "behaviour_autoencoder.json"), "w", encoding="utf-8") as f:
        json.dump(metadata, f, indent=2)

    # 7. Golden parity cases: raw vector + baseline -> expected input, reconstruction and error.
    golden = []
    rng = np.random.default_rng(SEED + 4)
    for idx in rng.choice(len(test), size=12, replace=False):
        c = test[idx]
        recon = run_tflite(c["x"])
        golden.append({
            "kind": c["kind"],
            "vector": c["vector"],
            "baseline": [None if s is None else {"mean": s[0], "std": s[1], "n": s[2]} for s in c["stats"]],
            "expected_input": [float(v) for v in c["x"]],
            "expected_mask": [float(v) for v in c["m"]],
            "expected_error": float(masked_errors(c["x"][None], c["m"][None], recon[None])[0]),
        })
    os.makedirs(TEST_ASSETS, exist_ok=True)
    with open(os.path.join(TEST_ASSETS, "golden_cases.json"), "w", encoding="utf-8") as f:
        json.dump({"model_version": MODEL_VERSION, "cases": golden}, f, indent=2)
    print(f"wrote model ({len(tflite_model)} bytes), metadata and {len(golden)} golden cases")


if __name__ == "__main__":
    main()
