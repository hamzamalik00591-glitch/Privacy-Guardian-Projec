# Privacy Guardian — Architecture & Design (v1, Phase 1 baseline)

Package: `com.example.privacyguardian` · Language: Kotlin · UI: Jetpack Compose + Material 3 · DB: Room on SQLite

---

## 1. What Privacy Guardian is

Privacy Guardian is a **standalone, on-device application security and privacy monitor**. It does not
scan files for virus signatures and it is not a chatbot. It builds an **evidence record** for every
visible installed app (identity, version history, declared vs. granted permissions, usage, AppOps
observations, optional VPN network metadata), learns a **per-app behavioural baseline**, scores
**deviation** with an on-device ML model, combines that with rule-based evidence into an
**explainable 0–100 risk score**, and lets an **evidence-bound AI investigator** explain what it found.

Every datum is tagged with its provenance:

| Provenance | Meaning | Example |
|---|---|---|
| `OBSERVED` | Returned directly by an Android API | `PackageInfo.requestedPermissions`, `UsageStats.lastTimeUsed` |
| `INFERRED` | Computed by our rules / ML from observed data | anomaly score, risk score |
| `UNAVAILABLE` | Android does not expose it to a normal app | another app's denied permission attempt |
| `SIMULATED_TEST` | Labelled test record used only for evaluation | rows generated for the ML evaluation dataset |

The UI and the AI layer never present `INFERRED` or `SIMULATED_TEST` data as `OBSERVED`.

---

## 2. Architecture

```
┌──────────────────────────── UI (Compose, Material 3) ────────────────────────────┐
│ Dashboard · Applications · AppDetails · AI Security · Alerts · Reports · Settings │
└───────────────▲──────────────────────────────────────────────────────────────────┘
                │ StateFlow<UiState>
┌───────────────┴──────────── ViewModels (Hilt) ───────────────────────────────────┐
└───────────────▲──────────────────────────────────────────────────────────────────┘
                │ suspend / Flow
┌───────────────┴──────────── Domain (use cases, models) ──────────────────────────┐
└──────▲─────────────────────▲──────────────────────▲──────────────────────────────┘
       │                     │                      │
┌──────┴──────┐   ┌──────────┴─────────┐   ┌────────┴───────────────────────────────┐
│ Repositories│   │ Monitoring sources │   │ AI layer                               │
│ (Room DAOs) │   │ PackageManager     │   │ features → LiteRT anomaly model        │
│             │   │ UsageStatsManager  │   │ risk engine (rules + ML, explainable)  │
│             │   │ AppOpsManager      │   │ investigation agent (typed tools)      │
│             │   │ VpnService         │   │ narrator: Gemini Nano → template       │
└─────────────┘   └────────────────────┘   │ optional cloud (Firebase AI Logic)     │
                                           └────────────────────────────────────────┘
Background: WorkManager (periodic + expedited one-shots), PACKAGE_* receiver,
            foreground service ONLY for the user-started VPN.
Security:   Android Keystore AES-256-GCM for sensitive columns, audit log, report export.
```

Rules:
* Composables never touch Android framework services; ViewModels never touch DAOs directly
  (repositories only).
* Workers and receivers call the same repositories/use cases as the UI.
* The AI layer reads from repositories only (it cannot reach the OS or the shell).

---

## 3. Project folder structure (final target)

```
PrivacyGuardian/
├── settings.gradle.kts
├── build.gradle.kts                      (project level)
├── gradle.properties
├── gradle/libs.versions.toml
├── gradle/wrapper/gradle-wrapper.properties
├── ml/                                    (Phase 6: Python training pipeline, not packaged)
│   ├── train_autoencoder.py
│   └── requirements.txt
└── app/
    ├── build.gradle.kts                   (app level)
    ├── proguard-rules.pro
    ├── schemas/                           (Room exported schemas, committed to Git)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── assets/models/             (Phase 6: behaviour_ae_v1.tflite + metadata json)
        │   ├── res/ (values, xml, drawable, mipmap)
        │   └── java/com/example/privacyguardian/
        │       ├── PrivacyGuardianApp.kt
        │       ├── MainActivity.kt
        │       ├── data/local/{database,dao,entities,converters}
        │       ├── data/repository/
        │       ├── di/
        │       ├── domain/{model,usecase}
        │       ├── monitoring/{apps,permissions,usage,appops,network,background}
        │       ├── ai/{features,litert,gemini,agent,anomaly,risk,investigation,privacy}
        │       ├── security/{encryption,audit}
        │       ├── services/vpn/
        │       ├── workers/
        │       ├── receivers/
        │       ├── notifications/
        │       ├── ui/{navigation,theme,components,screens/*}
        │       └── utils/
        ├── test/                          (JVM unit tests)
        └── androidTest/                   (Room + instrumentation tests)
```

Improvement over the suggested structure: ViewModels live next to their screen
(`ui/screens/dashboard/DashboardViewModel.kt`) instead of one global `viewmodel/` package, and
`domain/repository` interfaces are omitted — with a single data source per entity they would be
boilerplate; repositories are concrete classes injected by Hilt and are faked in tests with an
in-memory Room DB.

---

## 4. Technology stack (verified by a real build on 2026-12-10, Android Studio 2026.2.3 / JDK 25)

| Technology | Version | Purpose |
|---|---|---|
| Android Gradle Plugin | 9.5.3 (built-in Kotlin) | build |
| Gradle | 9.9.3 | build (runs on JDK 25) |
| Kotlin + Compose compiler plugin | 2.4.21 | language, Compose compiler |
| KSP | 2.3.15 | annotation processing (Room, Hilt) |
| Compose BOM | 2026.12.00 (+ material-icons-extended 1.7.8) | Compose UI, Material 3 |
| Hilt | 2.61 (+ androidx.hilt 1.4.0) | dependency injection, `hiltViewModel`, `@HiltWorker` |
| Room (+ Room Gradle plugin) | 2.8.5 | SQLite persistence, migrations, schema export |
| Lifecycle | 2.11.1 | ViewModel, `collectAsStateWithLifecycle` |
| Navigation Compose | 2.10.2 | navigation |
| WorkManager | 2.12.0 | periodic scans, risk analysis |
| Coroutines | 1.11.0 | async + Flow |
| LiteRT (`com.google.ai.edge.litert:litert`) | added in Phase 6 | on-device anomaly model |
| ML Kit GenAI (Gemini Nano) | added in Phase 8, optional, API 26+ | on-device explanations |
| Firebase AI Logic | added in Phase 8, optional | cloud explanation with consent |

Upgrade Kotlin, KSP and Hilt together, and re-run the tests after any upgrade.

## 5. SDK levels

* **minSdk 24** (Android 7.0). API 23 was the original goal, but current AndroidX
  (Navigation 2.10, Lifecycle 2.11 …) declares minSdk 24, which the manifest merger enforces.
  Runtime permissions, Keystore AES-GCM, AppOps and `UsageStatsManager` are all available on 24.
* **compileSdk 37.2** (Compose 1.13 requires 37.1+), **targetSdk 36** (Android 16, current
  Play requirement; targeting 37 is a separate, deliberate step).
* Feature gates checked at runtime by `DeviceCapabilityChecker`:
  * API 26+: ML Kit GenAI may be possible (still requires supported hardware → checked at runtime).
  * API 29+: `AppOpsManager.unsafeCheckOpNoThrow`, `ACCESS_BACKGROUND_LOCATION`.
  * API 30+: package visibility rules; `AppOpsManager.OnOpNotedCallback` applies to *own* app only.
  * API 33+: `POST_NOTIFICATIONS` runtime permission.

## 6. Older-device behaviour (API 24–28)

App discovery, permission inspection, Room history, usage stats, rule-based risk, statistical
fallback anomaly scoring and the template narrator all work. Gemini Nano is shown as
"Not supported on this device". LiteRT runs on CPU on every supported API level.

---

## 7. Room database design (schema v1)

All timestamps: `Long` epoch milliseconds UTC. All enums stored as TEXT (Room built-in enum support).

| # | Entity / table | Key | Purpose |
|---|---|---|---|
| 1 | `ApplicationEntity` / `applications` | `packageName` | identity, version, system flag, monitored flag, installed flag |
| 2 | `AppVersionHistoryEntity` / `app_version_history` | id, FK package | INSTALLED / UPDATED / REMOVED events |
| 3 | `PermissionEntity` / `permissions` | `permissionName` | catalogue: category, dangerous, min API |
| 4 | `AppPermissionEntity` / `app_permissions` | id, unique(package, permission) | current declared / granted / applicable state |
| 5 | `PermissionHistoryEntity` / `permission_history` | id | every detected change (never deleted on update) |
| 6 | `AppUsageEntity` / `app_usage` | id, unique(package, periodStart, periodEnd) | UsageStats snapshots |
| 7 | `SensitiveOperationEntity` / `sensitive_operations` | id | AppOps observations with source + provenance |
| 8 | `BehaviourProfileEntity` / `behaviour_profiles` | `packageName` | baseline mean/std per feature, sample count |
| 9 | `BehaviourObservationEntity` / `behaviour_observations` | id | feature vector per time window, `dataSource` REAL/SIMULATED_TEST |
| 10 | `AnomalyEntity` / `anomalies` | id | score, method (ML/fallback), model version, evidence |
| 11 | `RiskAssessmentEntity` / `risk_assessments` | id | score history, factors JSON |
| 12 | `SecurityAlertEntity` / `security_alerts` | id, unique `dedupKey` | alerts, status NEW/REVIEWED/DISMISSED |
| 13 | `NetworkObservationEntity` / `network_observations` | id | VPN metadata, attribution EXACT/PARTIAL/DEVICE_WIDE |
| 14 | `PrivacyPolicyEntity` / `privacy_policies` | `packageName` | URL, retrieval date, text, AI summary |
| 15 | `AIInvestigationEntity` / `ai_investigations` | id | trigger, findings JSON, engine used, confidence |
| 16 | `MonitoringSettingsEntity` / `monitoring_settings` | `id = 1` | singleton settings row |
| 17 | `AuditLogEntity` / `audit_log` | id | actor, action, encrypted details |

Foreign keys reference `applications.packageName` with `ON DELETE CASCADE`. Uninstalled apps are
**not** deleted — they get `isInstalled = false`, so history survives. Cascade only fires when the
user explicitly deletes an app's history. Indexes on every FK column and on timestamp columns used
for "recent" queries. `exportSchema = true` → `app/schemas/` so future migrations are testable.

---

## 8. AI architecture

1. **Feature extraction (`ai/features`)** — schema v1 (implemented in Phase 5), per app, per completed
   local day: foreground minutes, launches, foreground-service minutes, hours since last use,
   granted runtime permissions, permission changes, AppOps mode changes, network connections,
   distinct destinations, KB sent, version changed flag, flagged days in the previous 30.
   *Changes from the original plan:* "hour-of-day entropy" was replaced by foreground-service minutes
   (stored usage is per day, and background work is the more relevant privacy signal); "AppOps
   sensitive op count" became mode *changes*, because access counts are system-only. Unavailable
   features (network until Phase 9, foreground service before Android 10) are stored as JSON `null`,
   never 0. Normalised with the app's own baseline (z-score) and global min/max.
2. **Anomaly model (`ai/litert`, `ai/anomaly`)** — implemented in Phase 6 as `ae-v1-sim`: a dense
   **autoencoder** (12→8→4→8→12) trained with TensorFlow 2.22 on *simulated* normal app-days
   (`ml/simulate.py`, labelled SIMULATED), exported to `.tflite` (3.6 KB) and run with the LiteRT 2.4.2
   `Interpreter`. Input = per-feature z-score against the app's baseline, clipped [−5, 10] / 5, masked
   where unavailable. Reconstruction error → score = err / (err + threshold); threshold = 99th percentile
   of validation error, stored in the metadata JSON with the model version, schema and normalisation,
   which the app validates before use. The model decides when it loads; the z-score detector always
   runs alongside, is stored for comparison, and decides alone when the model is unavailable.
   An on-device parity test checks Kotlin against Python golden cases. See `ml/README.md`.
   **Fallback** (implemented in Phase 5, `ai/anomaly/StatisticalBaseline`, version `zscore-v1`):
   one-sided per-feature z-score against the app's last 28 non-flagged days, std floored per feature;
   a day is unusual only if z ≥ 4 **and** the absolute increase passes a per-feature minimum.
   Baseline trusted after 7 days. Score = maxZ / (maxZ + 3). It is labelled `STATISTICAL_FALLBACK`,
   never "ML".
3. **Risk engine (`ai/risk`)** — implemented in Phase 7 as `rules-v1` (pure `RiskEngine`, stored by
   `RiskAssessor`). Factors, each with points, a reason, an evidence source and OBSERVED/INFERRED:
   highly sensitive permissions allowed (10 each, max 25), sensitive permissions allowed (4 each, max 16),
   special access on (overlay 12, all files 12, usage access 8, settings 6; max 25), new sensitive
   permissions in 30 days (8 each, max 16), recently granted (4 each, max 8), unused but keeps access (10),
   install source not recorded / sideloaded (6, user apps only), target SDK < 23 (15) or < 29 (6),
   background work without use (8), statistical unusual day (10). ML points = bounded share of the latest
   ML anomaly score (max 30 if flagged, 10 if not), so the model alone can never exceed Medium.
   Network novelty is listed as "not assessed" until Phase 9. Score = min(100, rules + ML);
   0–24 Low, 25–49 Medium, 50–74 High, 75–100 Critical. Scored apps: user apps and monitored system apps.
   A new assessment is stored only when the score or factors change; monitored apps rising into High or
   Critical raise an alert.
4. **Investigation agent (`ai/agent`, `ai/investigation`)** — Kotlin orchestrator with typed tools
   (`GetAppDetails`, `GetPermissionHistory`, `GetUsage`, `GetAnomalies`, `GetNetworkMetadata`,
   `GetRiskScore`, `RequestRescan`). A deterministic planner picks tools from the trigger type; every
   finding carries `evidenceSource`, `evidenceIds`, `confidence`. Tools are read-only except
   `RequestRescan`, which only enqueues a WorkManager job. No shell, no settings changes.
5. **Narrator (`ai/gemini`)** — turns the structured findings into plain language:
   Gemini Nano via ML Kit GenAI when `checkFeatureStatus` reports available → otherwise a template
   narrator. Prompt contains only the findings JSON and instructs the model to not add facts;
   output is post-checked (it may only mention permissions present in the evidence).
6. **Optional cloud** — Firebase AI Logic, off by default, consent screen lists exactly which fields
   are sent (package name, permission names, scores — no usage timelines, no IPs).

Evaluation (Phase 12): labelled controlled dataset (`SIMULATED_TEST`) → precision, recall, F1, FPR,
latency, inference time for rules-only vs ML-only vs combined.

---

## 9. What Android lets us monitor

* Installed packages visible to us, versions, install/update times, installer (`PackageManager`).
* Package added / replaced / removed broadcasts while Privacy Guardian's process runs (runtime receiver;
  since Android 8 they no longer reach manifest receivers, except `PACKAGE_FULLY_REMOVED`), plus an hourly
  re-scan as the safety net.
* Declared permissions (`requestedPermissions`) and their granted flag
  (`requestedPermissionsFlags & REQUESTED_PERMISSION_GRANTED`).
* Usage history (`UsageStatsManager`) once the user grants Usage Access.
* AppOps mode for another app's op via `checkOpNoThrow`/`unsafeCheckOpNoThrow` (what is allowed —
  **not** a live access log).
* VPN-routed traffic metadata (IP, port, protocol, size, DNS question names) after VPN consent;
  per-app attribution only via `ConnectivityManager.getConnectionOwnerUid` (API 29+, only for
  connections that our VPN owns) — otherwise labelled DEVICE_WIDE.

## 10. What Android restricts (we will not fake these)

* Live camera/mic/location access events of other apps (`OnOpNotedCallback` covers only our app;
  `getHistoricalOps` / `PermissionManager` usage history are system-only).
* Other apps' denied permission attempts.
* Granting/revoking permissions of other apps (user does it in Settings; we deep-link).
* Intercepting app launches.
* Reading HTTPS content (no MITM, no certificate install).
* Guaranteed uninterrupted background execution (Doze, App Standby; WorkManager min period 15 min).
* `QUERY_ALL_PACKAGES` is a Play-restricted permission; it is acceptable for a security app,
  but a store listing requires a declaration. We declare it (Phase 2) and show the visible count.
* Since Android 8, `PACKAGE_ADDED/REPLACED/REMOVED` reach only runtime-registered receivers (process alive).
  Phase 2 registers one in `Application.onCreate`, declares the exempt `PACKAGE_FULLY_REMOVED` in the manifest,
  and runs an hourly WorkManager inventory scan as the safety net. Receivers only queue a scan; the scan
  re-reads PackageManager, so broadcast contents are never trusted.

## 11. Development phases

1 Foundation · 2 App discovery · 3 Permission intelligence · 4 Usage & background ·
5 Behaviour profiles · 6 ML (train, export, LiteRT) · 7 Risk engine · 8 AI investigation agent ·
9 VPN network monitoring · 10 Privacy intelligence · 11 Alerts & reports · 12 Testing & evaluation.

* Permission grant/revoke events are not broadcast to third-party apps (`OnPermissionsChangedListener` needs a
  signature permission). Phase 3 re-reads grant flags on every scan and when permission screens resume.
* Special-access permissions are AppOps-controlled; their manifest grant flag is not the user's setting, so
  Phase 3 never reports them as granted/revoked.

* Another app's AppOps mode must be read with `unsafeCheckOpRawNoThrow` (API 29+). `unsafeCheckOpNoThrow`
  evaluates `MODE_FOREGROUND` against the app's current state and returns "ignored" whenever it is not on screen.
* Schema v2 (Phase 4) adds `applications.lastUsedAt` via `Migrations.MIGRATION_1_2` (null = never checked,
  0 = no use recorded by Android). `MigrationTest` validates the upgrade against the exported schemas.

* Phase 8 (implemented): investigation agent `plan-v1` — `ai/investigation` (pure planner, finding rules, recommender,
  template narrator, narration guard), `ai/agent` (Room-backed typed tools, orchestrator), `ai/gemini` (ML Kit GenAI
  Prompt API 1.0.0, used only on API 26+ when AICore reports AVAILABLE, never in background). ML Kit's INTERNET /
  ACCESS_NETWORK_STATE are removed from the merged manifest. New MEDIUM+ alerts of monitored apps are investigated
  after each scan (template narrator). Cloud AI is not configured. See README "How the investigation agent works".

* Phase 9 (implemented): optional user-started local VPN (`services/vpn`). `PrivacyVpnService` routes IPv4 into a
  TUN interface; `PacketRelay` re-sends TCP/UDP through protected sockets (payload untouched, nothing decrypted or
  blocked) and records per-connection metadata; attribution via `getConnectionOwnerUid` (API 29+) as EXACT_UID /
  PARTIAL / DEVICE_WIDE; DNS names (from relayed DNS answers) encrypted with the Keystore. Schema **v3** adds
  `vpn_sessions` (`MIGRATION_2_3`): network features, the `rules-v2` network factor and NETWORK_PATTERN alerts use a
  day only when sessions cover it entirely. IPv6 is not routed; ICMP is dropped while running. INTERNET and
  ACCESS_NETWORK_STATE are declared again for the relay; ML Kit's datatransport upload backend is removed instead.

* Phase 10 (implemented): privacy intelligence (`ai/privacy`). The user supplies an app's policy (HTTPS fetch on
  request, or pasted text); text and extracted sentences are Keystore-encrypted in `privacy_policies`, the topic list
  is stored in clear. `PolicyAnalyzer` (`policy-v1`) matches sentences to 13 data types and 8 practices and compares
  declared sensitive permissions with mentioned data types; summary by Gemini Nano (guarded) or template. The agent's
  `GET_PRIVACY_POLICY` tool reads only the topic list. No schema change, no new permissions.

* Phase 11 (implemented): alert management (pure `AlertPresentation` filters, detail page with evidence origin,
  restore, bulk review) and reports (`ReportRepository` snapshot → pure `ReportBuilder` → `ReportRender` text/JSON →
  `ReportExporter` PDF / share / password-encrypted `.pgreport` via `ReportCrypto`: PBKDF2-HMAC-SHA256 → AES-256-GCM,
  header as AAD). `tools/DecryptReport.java` opens exports on a computer. No schema change, no new permissions.

## 12. Phase files

See `README.md` → "Phase 11 files" (and the Phase 10, 9 and 8 tables). Earlier phases' files are unchanged except where that table marks them "changed".
