"""
Reproducible SIMULATED dataset for training and evaluating the behaviour autoencoder.

There is no public, labelled dataset of per-app daily Android behaviour, and real device data from this
project is unlabelled (and private). The app days generated here are therefore synthetic. Every record
produced from this module is SIMULATED_TEST data. It must never be presented as an observation of a
real device, and the evaluation metrics measured on it describe the model's behaviour on these
assumptions only.

Assumptions (deliberately simple and documented):
  * Each app follows an archetype (messaging, social, utility, music, game, rarely used, background sync)
    with a typical daily screen time, opens per minute, foreground-service time and network volume.
  * Day-to-day variation is log-normal, with a weekend factor and random "not used today" days.
  * Opens and network traffic are correlated with usage; permission / setting changes are rare events.
  * Network features exist only for some apps (the app's VPN module is optional), foreground-service
    time is missing for a few apps (pre-Android 10): those are stored as None, like on the device.

Injected anomalies (labelled anomalous) for evaluation only:
  background_spike  - hours of foreground-service time with normal screen time
  permission_burst  - several permission changes, new grants and a special-access change in one day
  exfiltration      - large data sent and many new destinations without matching screen time
  silent_activity   - a rarely used app suddenly works in the background and on the network

Benign variations (labelled normal) for measuring false positives:
  heavy_use         - the user uses the app 3-4x more than usual (screen time and opens together)
  update_day        - the app updates (version flag) on an otherwise normal day
"""

import numpy as np

import feature_spec as fs

ARCHETYPES = {
    #                fg_min  cv    opens/min fgs_min net_conn_per_min kb_per_conn p_unused perms
    "messaging":    (45.0,   0.5,  0.6,      20.0,   6.0,             8.0,        0.02,    4),
    "social":       (70.0,   0.6,  0.25,     5.0,    10.0,            30.0,       0.05,    3),
    "utility":      (6.0,    0.8,  0.8,      0.0,    2.0,             4.0,        0.40,    1),
    "music":        (10.0,   0.7,  0.3,      120.0,  1.5,             20.0,       0.20,    1),
    "game":         (40.0,   0.9,  0.08,     0.0,    3.0,             15.0,       0.30,    0),
    "rarely_used":  (3.0,    1.0,  0.7,      0.0,    1.0,             3.0,        0.85,    2),
    "sync":         (2.0,    0.8,  0.5,      30.0,   1.0,             25.0,       0.50,    2),
}


class SimApp:
    def __init__(self, rng: np.random.Generator, archetype: str):
        fg, cv, opm, fgs, cpm, kbc, p_unused, perms = ARCHETYPES[archetype]
        scale = rng.lognormal(0.0, 0.5)  # apps of one archetype still differ
        self.archetype = archetype
        self.fg = fg * scale
        self.cv = cv
        self.opm = opm * rng.uniform(0.7, 1.3)
        self.fgs = fgs * rng.uniform(0.5, 1.5)
        self.cpm = cpm * rng.uniform(0.5, 1.5)
        self.kbc = kbc * rng.uniform(0.5, 2.0)
        self.p_unused = p_unused
        self.perms = perms
        self.has_network = rng.random() < 0.5
        self.has_fgs = rng.random() > 0.1
        self.rng = rng

    def day(self, d: int, last_use_hours: float) -> dict:
        r = self.rng
        weekend = 1.3 if d % 7 in (5, 6) else 1.0
        used = r.random() > self.p_unused
        fg = self.fg * weekend * r.lognormal(0.0, self.cv) if used else 0.0
        launches = float(r.poisson(max(fg * self.opm, 0.0))) if used else 0.0
        if used and launches == 0:
            launches = 1.0
        fgs = self.fgs * r.lognormal(0.0, 0.4) if self.fgs > 0 and r.random() < 0.85 else 0.0
        conns = r.poisson(self.cpm * (fg + 0.2 * fgs) + 2) if self.has_network else None
        return {
            "fg": fg, "launches": launches, "fgs": fgs if self.has_fgs else None,
            "hours_since": 0.0 if used else last_use_hours + 24.0,
            "perms": float(self.perms),
            "perm_changes": float(r.random() < 0.01),
            "appops_changes": float(r.random() < 0.005),
            "conns": None if conns is None else float(conns),
            "dests": None if conns is None else float(max(1, int(np.sqrt(conns) + r.integers(0, 3)))),
            "kb": None if conns is None else float(conns * self.kbc * r.lognormal(0.0, 0.3)),
            "version": float(r.random() < 0.03),
            "prior": 0.0,
        }


def to_vector(day: dict) -> list:
    """Same order and units as BehaviourFeatures.build(); None = unavailable."""
    # Used that day: hours from the last use to the end of the day. Not used: time since the last use day.
    hours = float(day.get("hours_into_day", 6.0)) if day["fg"] > 0 else min(day["hours_since"], fs.MAX_HOURS_SINCE_USE)
    return [
        day["fg"], day["launches"], day["fgs"], hours, day["perms"], day["perm_changes"],
        day["appops_changes"], day["conns"], day["dests"], day["kb"], day["version"], day["prior"],
    ]


def baseline_stats(history: list) -> list:
    """Mean / sample std / count per feature over vectors, ignoring None (as StatisticalBaseline.profile)."""
    stats = []
    for i in range(fs.N):
        vals = np.array([v[i] for v in history if v[i] is not None], dtype=np.float64)
        if len(vals) == 0:
            stats.append(None)
            continue
        std = float(np.std(vals, ddof=1)) if len(vals) > 1 else 0.0
        stats.append((float(np.mean(vals)), std, len(vals)))
    return stats


def normalise(vector: list, stats: list):
    """Model input and mask, identical to ai/litert/ModelInput.kt."""
    x = np.zeros(fs.N, dtype=np.float32)
    m = np.zeros(fs.N, dtype=np.float32)
    for i in range(fs.N):
        if vector[i] is None or stats[i] is None:
            continue
        mean, std, _ = stats[i]
        z = (vector[i] - mean) / max(std, fs.STD_FLOORS[i])
        x[i] = np.clip(z, fs.CLIP_LOW, fs.CLIP_HIGH) / fs.INPUT_SCALE
        m[i] = 1.0
    return x, m


def statistical_flag(vector: list, stats: list) -> bool:
    """Python copy of StatisticalBaseline.score() for the comparison in the evaluation."""
    for i in range(fs.N):
        if not fs.SCORED[i] or vector[i] is None or stats[i] is None:
            continue
        mean, std, _ = stats[i]
        if vector[i] <= mean:
            continue
        z = (vector[i] - mean) / max(std, fs.STD_FLOORS[i])
        if z >= fs.Z_THRESHOLD and vector[i] - mean >= fs.MIN_DELTAS[i]:
            return True
    return False


def meaningful_increase(vector: list, stats: list) -> bool:
    """True if any scored feature rose by at least its minimum absolute amount (app guard for ML alerts)."""
    for i in range(fs.N):
        if fs.SCORED[i] and vector[i] is not None and stats[i] is not None:
            if vector[i] - stats[i][0] >= fs.MIN_DELTAS[i]:
                return True
    return False


def simulate_app_days(rng, app: SimApp, days: int) -> list:
    out, last_use = [], 48.0
    for d in range(days):
        day = app.day(d, last_use)
        day["hours_into_day"] = float(rng.uniform(1.0, 20.0))
        last_use = 0.0 if day["fg"] > 0 else day["hours_since"]
        out.append(day)
    return out


def inject(rng, app: SimApp, day: dict, kind: str) -> dict:
    d = dict(day)
    if kind == "background_spike":
        d["fgs"] = (d["fgs"] or 0.0) + rng.uniform(120, 300) if app.has_fgs else None
        if d["fgs"] is None:  # cannot express this anomaly without the feature
            d["perm_changes"] += 3.0
            d["perms"] += 2.0
    elif kind == "permission_burst":
        d["perm_changes"] += float(rng.integers(2, 6))
        d["perms"] += float(rng.integers(1, 4))
        d["appops_changes"] += 1.0
    elif kind == "exfiltration":
        if d["conns"] is not None:
            d["conns"] = d["conns"] * rng.uniform(4, 8) + 100
            d["dests"] = d["dests"] + rng.uniform(15, 40)
            d["kb"] = d["kb"] * rng.uniform(15, 40) + 20000
        else:
            d["fgs"] = (d["fgs"] or 0.0) + rng.uniform(150, 400) if app.has_fgs else d["fgs"]
            d["appops_changes"] += 1.0
    elif kind == "silent_activity":
        d["fgs"] = (d["fgs"] or 0.0) + rng.uniform(60, 240) if app.has_fgs else d["fgs"]
        if d["conns"] is not None:
            d["conns"] += rng.uniform(150, 400)
            d["kb"] += rng.uniform(5000, 30000)
            d["dests"] += rng.uniform(10, 25)
        d["appops_changes"] += 1.0
    elif kind == "heavy_use":
        factor = rng.uniform(3, 4)
        d["fg"] = max(d["fg"], app.fg) * factor
        d["launches"] = max(d["launches"], 1.0) * factor
        if d["conns"] is not None:
            d["conns"] *= factor
            d["kb"] *= factor
    elif kind == "update_day":
        d["version"] = 1.0
    return d


ANOMALY_KINDS = ["background_spike", "permission_burst", "exfiltration", "silent_activity"]
BENIGN_KINDS = ["heavy_use", "update_day"]


def build_normal_set(seed: int, n_apps: int, days: int = 60):
    """(inputs, masks) for every day that has an established baseline. All SIMULATED normal behaviour."""
    rng = np.random.default_rng(seed)
    xs, ms = [], []
    kinds = list(ARCHETYPES)
    for _ in range(n_apps):
        app = SimApp(rng, kinds[rng.integers(len(kinds))])
        vectors = [to_vector(d) for d in simulate_app_days(rng, app, days)]
        for t in range(fs.MIN_BASELINE_DAYS, days):
            stats = baseline_stats(vectors[max(0, t - fs.MAX_BASELINE_DAYS):t])
            x, m = normalise(vectors[t], stats)
            xs.append(x)
            ms.append(m)
    return np.array(xs), np.array(ms)


def build_test_set(seed: int, n_apps: int, days: int = 45):
    """Labelled test cases: (vector, baseline stats, input, mask, label, kind)."""
    rng = np.random.default_rng(seed)
    cases = []
    kinds = list(ARCHETYPES)
    for _ in range(n_apps):
        app = SimApp(rng, kinds[rng.integers(len(kinds))])
        sim = simulate_app_days(rng, app, days)
        vectors = [to_vector(d) for d in sim]
        for t, kind in zip(rng.choice(np.arange(30, days), size=4, replace=False),
                           ["normal", rng.choice(BENIGN_KINDS), rng.choice(ANOMALY_KINDS), rng.choice(ANOMALY_KINDS)]):
            stats = baseline_stats(vectors[t - fs.MAX_BASELINE_DAYS:t])
            day = sim[t] if kind == "normal" else inject(rng, app, sim[t], kind)
            vec = to_vector(day)
            x, m = normalise(vec, stats)
            cases.append({"vector": vec, "stats": stats, "x": x, "m": m,
                          "label": kind in ANOMALY_KINDS, "kind": kind})
    return cases
