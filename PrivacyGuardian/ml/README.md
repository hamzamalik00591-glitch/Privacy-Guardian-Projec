# Behaviour anomaly model (Phase 6)

A dense autoencoder (12 → 8 → 4 → 8 → 12) that learns which day-to-day deviations from an app's own
baseline normally occur together. A day it cannot reconstruct well is unusual. It runs on the phone
with LiteRT; nothing is sent anywhere.

## Data: simulated, and labelled as such

There is no public, labelled dataset of per-app daily Android behaviour, and real data from the app is
private and unlabelled. Training and evaluation therefore use a **reproducible simulated dataset**
(`simulate.py`): app archetypes (messaging, social, utility, music, game, rarely used, background sync)
with documented assumptions, plus injected anomalies for evaluation. Everything produced here is
`SIMULATED_TEST` data. The evaluation numbers describe the model on these assumptions, not on real phones.

## Reproduce

From the `PrivacyGuardian` folder (Windows, Python 3.12):

```
python -m venv ml\.venv
ml\.venv\Scripts\python.exe -m pip install -r ml\requirements.txt
ml\.venv\Scripts\python.exe ml\train_autoencoder.py
```

Seeds are fixed, so the same model, threshold and metrics are produced every time. The script writes:

| File | Purpose |
|---|---|
| `app/src/main/assets/ml/behaviour_autoencoder.tflite` | LiteRT model (≈3.6 KB) |
| `app/src/main/assets/ml/behaviour_autoencoder.json` | schema, normalisation, threshold, training info, evaluation |
| `app/src/androidTest/assets/ml/golden_cases.json` | 12 cases for the on-device parity test |

## Input (shared with the app)

For each of the 12 features of schema v1 (`feature_spec.py` = `BehaviourFeature.kt`):
`z = (value − baseline mean) / max(baseline std, floor)`, clipped to [−5, 10], divided by 5.
Unavailable features (e.g. network while the VPN module does not exist) are 0 with mask 0 and are excluded
from the reconstruction error. The app refuses the model if the metadata's schema, feature names, floors or
clip range differ from its own (it then uses the statistical detector).

## Decision rule

* Reconstruction error = mean squared error over available features.
* Threshold = 99th percentile of the error on simulated **normal** validation days (0.0293 for `ae-v1-sim`).
* The app alerts only if the error is above the threshold **and** at least one scored feature rose by its
  minimum absolute amount (same guard as the statistical detector).

## Evaluation (`ae-v1-sim`, 1,200 simulated labelled cases)

| Detector | Precision | Recall | F1 | False-positive rate |
|---|---|---|---|---|
| ML + app guard (what the app does) | 0.927 | 0.957 | 0.942 | 7.5% |
| ML alone | 0.918 | 0.957 | 0.937 | 8.5% |
| Statistical z-score (Phase 5) | 0.908 | 0.938 | 0.923 | 9.5% |
| Either detector | 0.889 | 0.957 | 0.921 | 12.0% |

Recall by anomaly type: background spike 0.97, permission burst 1.00, exfiltration 0.93, silent activity 0.93.
False positives: 1 of 300 normal days, 3 of 149 update days, **41 of 151 heavy-use days**. That last
figure is the model's main weakness: a day of much heavier personal use can look unusual. It is shown in
the app's AI Security tab rather than tuned away.
