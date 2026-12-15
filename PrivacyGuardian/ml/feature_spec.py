"""
Feature schema v1 - must match app/src/main/java/.../ai/features/BehaviourFeatures.kt exactly.

The Android app refuses to use the model if the metadata written by train_autoencoder.py does not
match its own schema version, feature names, std floors or clip range (it then falls back to the
statistical detector), so a mismatch can never silently produce wrong scores.
"""

SCHEMA_VERSION = 1

FEATURES = [
    # name,                          scored, std_floor, min_delta
    ("FOREGROUND_MINUTES",            True,   5.0,      30.0),
    ("LAUNCHES",                      True,   2.0,      10.0),
    ("FOREGROUND_SERVICE_MINUTES",    True,   5.0,      30.0),
    ("HOURS_SINCE_LAST_USE",          False,  6.0,      24.0),
    ("GRANTED_DANGEROUS_PERMISSIONS", True,   0.5,      1.0),
    ("PERMISSION_CHANGES",            True,   0.5,      1.0),
    ("APPOPS_MODE_CHANGES",           True,   0.5,      1.0),
    ("NETWORK_CONNECTIONS",           True,   5.0,      50.0),
    ("DISTINCT_DESTINATIONS",         True,   2.0,      10.0),
    ("KILOBYTES_OUT",                 True,   100.0,    1024.0),
    ("VERSION_CHANGED",               False,  0.5,      1.0),
    ("PRIOR_ANOMALIES",               False,  0.5,      1.0),
]

NAMES = [f[0] for f in FEATURES]
SCORED = [f[1] for f in FEATURES]
STD_FLOORS = [f[2] for f in FEATURES]
MIN_DELTAS = [f[3] for f in FEATURES]
N = len(FEATURES)

MAX_HOURS_SINCE_USE = 720.0

# Model input normalisation (shared with the app): z = (x - mean) / max(std, floor),
# clipped to [CLIP_LOW, CLIP_HIGH], then divided by INPUT_SCALE. Unavailable features -> 0 with mask 0.
CLIP_LOW = -5.0
CLIP_HIGH = 10.0
INPUT_SCALE = 5.0

# Baseline rules (shared with ai/anomaly/StatisticalBaseline.kt).
MIN_BASELINE_DAYS = 7
MAX_BASELINE_DAYS = 28
Z_THRESHOLD = 4.0
