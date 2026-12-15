# Privacy Guardian — Project Handoff (state after Phase 7, 2026-12-11)

> **UPDATE — Phase 11 is done (2026-12-14, version 0.11.0-phase11, versionCode 11).** Alert management (filters,
> `AlertDetailScreen`, restore, mark all reviewed), Reports tab + per-app reports (`domain/report`,
> `ReportRepository`, `ReportExporter`), encrypted export `ReportCrypto` + `tools/DecryptReport.java`, sample PDF in
> `docs/samples/`. Tests: 97 unit, 55 instrumentation, all passing, no warnings. Live-verified: alert filters and
> status actions, encrypted export via the file picker decrypted on the PC, PDF rendered. Next: Phase 12 (testing
> & evaluation: rules-only vs ML-only vs combined on SIMULATED_TEST data, latency, final documentation).
>
> **Earlier update — Phase 10 is done (2026-12-14, version 0.10.0-phase10, versionCode 10).** Privacy intelligence in
> `ai/privacy` (PolicyText, PolicyAnalyzer `policy-v1`, PolicyJson, HttpsPolicyFetcher, PolicyIntelligence), policy
> screen `ui/screens/policy`, agent tool `GET_PRIVACY_POLICY` (user plan now has 7 tools). No schema change, no new
> permissions. Tests: 92 unit, 53 instrumentation, all passing, no warnings. Live-verified by fetching Google's
> Chrome overview page (163 words → "may be partial" warning) and the full Google policy (9,143 words, all Chrome
> permissions matched). Keyword false positives found on real text were fixed with regression tests.
> Next: Phase 11 (alerts & reports: full alert management, Reports tab, encrypted export).
>
> **Earlier update — Phase 9 is done (2026-12-14, version 0.9.0-phase9, versionCode 9).** Local VPN network monitor
> (`services/vpn`), schema **v3** (`vpn_sessions`, `MIGRATION_2_3`), risk engine **`rules-v2`**, NETWORK_PATTERN alerts.
> INTERNET + ACCESS_NETWORK_STATE are declared again (needed by the relay); ML Kit's datatransport "cct" backend is
> removed in the manifest instead. Tests: 83 unit, 49 instrumentation, all passing, no warnings. Live-verified on the
> emulator (consent dialog, systemExempted FGS, transparent HTTP, per-app attribution, stop). Emulator tricks:
> VPN consent can be reset with `adb shell appops set com.example.privacyguardian ACTIVATE_VPN default`; use a pushed
> script for `nc` tests (PowerShell breaks inline quoting). The emulator boots from an old snapshot, so Chrome's
> RECORD_AUDIO is granted at boot. Next: Phase 10 (privacy intelligence; policy fetching must be user-initiated).
>
> **Earlier update — Phase 8 is done (2026-12-11, version 0.8.0-phase8, versionCode 8).** See `README.md` for the Phase 8
> design, files, permissions, verification and limitations. Tests: 68 unit, 42 instrumentation, all passing; no build
> warnings. Decisions by the user: Gemini Nano via ML Kit `genai-prompt` 1.0.0 with INTERNET/ACCESS_NETWORK_STATE
> stripped from the merged manifest; cloud AI skipped (no Firebase). Sections 4, 8 and 11 below still describe
> Phase 7 and should be refreshed. Next: Phase 9 (VPN) — it will need to revisit the removed INTERNET permission.

> **How to use this file in a new chat:** paste or attach this whole file and say, for example,
> *"Continue the Privacy Guardian project from this handoff. Start Phase 8."*
> The project lives at `C:\Users\DELL\Desktop\PRIVACY_GUARDIAN\PrivacyGuardian`. If the new chat can read
> files, it should also read `README.md`, `docs/ARCHITECTURE.md` and `ml/README.md` there before changing code.

---

## 1. Who the user is and what they want

* BS Computer Science student; **Information Security semester project**.
* Building **Privacy Guardian**, an Android app security & privacy monitor, **phase by phase (12 phases)**.
* Wants complete, copy-paste-ready, *tested* code, delivered one phase at a time, each followed by an
  end-of-phase report. Prefers plain, honest explanations of what works and what doesn't.
* Has Android Studio installed; the assistant builds, tests and runs everything from the shell and the emulator.

## 2. Non-negotiable rules from the original specification

1. **Strict project isolation:** build ONLY Privacy Guardian. Never create a second app, test app, game or
   companion app. (For live install tests, use the project's own androidTest APK or system apps on the emulator.)
2. **No fake data:** never present invented monitoring data as real. Every datum is labelled
   `OBSERVED`, `INFERRED`, `UNAVAILABLE` or `SIMULATED_TEST` (enum `DataProvenance`). The UI and AI layer must
   never upgrade INFERRED/SIMULATED to OBSERVED.
3. **No invented capabilities:** public Android APIs only. No hidden/reflection APIs, no root, no shell, no HTTPS
   man-in-the-middle, no certificate installs, no claims Android doesn't support.
4. **AI never acts on its own:** never revoke permissions, uninstall/block apps or change settings. It may only
   explain, recommend, and (agent) request a rescan.
5. **Privacy:** data stays on the device; sensitive fields encrypted with Android Keystore AES-256-GCM; cloud AI
   optional, off by default, only after explicit consent; **never put API keys in source or Git**
   (`google-services.json`, `secrets.properties` are git-ignored).
6. **Code quality:** complete code with file paths, no TODOs, no imaginary APIs.
7. **End-of-phase report must list:** files created/modified, features, required permissions, build & test
   instructions, known limitations, and what actually works (verified).

## 3. Environment and exact commands

| Item | Value |
|---|---|
| Project path | `C:\Users\DELL\Desktop\PRIVACY_GUARDIAN\PrivacyGuardian` (Windows 11, PowerShell 5.1) |
| Android Studio | 2026.2.3, bundled JDK 25 at `C:\Program Files\Android\Android Studio\jbr` |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk` (adb in `platform-tools`) |
| Emulator AVD | `Medium_Phone_API_37.0` (Android 17, API 37; all 264 apps on it are **system apps**) |
| Python (ML only) | 3.12.10; project venv `ml\.venv` with TensorFlow 2.22.0 (git-ignored) |
| Git | **Not a git repository yet. Nothing has been committed.** |

```powershell
# from the PrivacyGuardian folder
$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
.\gradlew.bat testDebugUnitTest
.\gradlew.bat connectedDebugAndroidTest      # needs a running emulator/device
```

```powershell
# start the emulator headless and wait for boot
$sdk="$env:LOCALAPPDATA\Android\Sdk"
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList "-avd","Medium_Phone_API_37.0","-no-window","-no-audio","-no-snapshot-save","-no-boot-anim" -WindowStyle Hidden
& "$sdk\platform-tools\adb.exe" wait-for-device
# stop it: & "$sdk\platform-tools\adb.exe" emu kill
```

Useful emulator tricks used so far (always restore afterwards):
* Grant Usage Access to the app: `adb shell appops set com.example.privacyguardian GET_USAGE_STATS allow`
* Grant notifications: `adb shell pm grant com.example.privacyguardian android.permission.POST_NOTIFICATIONS`
* Simulate a permission change on a real app: `adb shell pm grant/revoke com.android.chrome android.permission.RECORD_AUDIO`
* Check Android's own view: `adb shell appops get com.android.chrome FINE_LOCATION`, `adb shell dumpsys package <pkg>`
* Live install test: `adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` then `adb uninstall com.example.privacyguardian.test`
* Open an app profile via deep link: `adb shell am start -a com.example.privacyguardian.action.OPEN_APP -n com.example.privacyguardian/.MainActivity --es com.example.privacyguardian.extra.PACKAGE com.android.chrome`
* After boot the emulator's Pixel Launcher often shows "isn't responding" → tap Wait/Close; it's unrelated to the app.
* Onboarding "Skip" button is at about (138, 2211) on the 1080×2400 screen; bottom tabs at y≈2232 (x: 80 Dashboard, 264 Apps, 447 AI, 630 Alerts, 814 Reports, 998 Settings).

## 4. Toolchain (verified by real builds)

AGP **9.4.0** (built-in Kotlin, so the `kotlin-android` plugin is NOT applied) · Gradle **9.9.3** (wrapper present) ·
Kotlin **2.4.21** · KSP **2.3.15** · Hilt **2.61** + androidx.hilt **1.4.0** (`hilt-lifecycle-viewmodel-compose`, `hilt-work`) ·
Room **2.8.5** + Room Gradle plugin (schemas in `app/schemas/`) · Compose BOM **2026.12.00** + material-icons-extended **1.7.8** ·
Lifecycle **2.11.1** · Navigation **2.10.2** · WorkManager **2.12.0** · Coroutines **1.11.0** · core-ktx **1.19.1** ·
activity-compose **1.13.0** · **LiteRT 2.4.2** (`com.google.ai.edge.litert:litert`, uses `org.tensorflow.lite.Interpreter`) ·
kotlinx-serialization-core **1.8.1 as a Gradle *constraint*** (needed by room-testing's MigrationTestHelper).

* `compileSdk { version = release(37) { minorApiLevel = 2 } }` (Compose 1.13 needs 37.1+), **targetSdk 36**, **minSdk 24**.
* `hiltViewModel` import: `androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel`.
* `androidResources { noCompress += "tflite" }` (model is memory-mapped).
* Current version: `versionCode 7`, `versionName "0.7.0-phase7"`.
* Tests: **49 unit tests, 36 instrumentation tests, all passing**. Build has **no compiler warnings**.

## 5. Manifest and permissions (current)

* `PACKAGE_USAGE_STATS` (special access, user grants in Settings), `QUERY_ALL_PACKAGES` (package visibility on 11+;
  Play-restricted, acceptable for a security app), `POST_NOTIFICATIONS` (requested only from Settings).
* **No `INTERNET` permission yet** — the app makes no network calls. (Phase 9 VPN / Phase 10 policy fetch / optional
  cloud AI will need to revisit this.)
* `allowBackup=false`, data-extraction rules exclude everything. WorkManager default initializer removed
  (Hilt `Configuration.Provider` in `PrivacyGuardianApp`).
* Receivers: `PackageChangeReceiver` (manifest: `PACKAGE_FULLY_REMOVED`; also registered at runtime in
  `PrivacyGuardianApp.onCreate` for ADDED/REPLACED/REMOVED), `MonitorAppActionReceiver` (not exported).
* `MainActivity` is `singleTop`; handles deep link action `com.example.privacyguardian.action.OPEN_APP` (validated package name).

## 6. Architecture overview

Package `com.example.privacyguardian`. Compose + Material 3 UI → ViewModels (Hilt, next to their screen) →
repositories (concrete classes over Room DAOs) → monitoring sources (PackageManager, UsageStatsManager,
AppOpsManager) and the AI layer (features → statistical baseline + LiteRT model → risk engine).

**Background pipeline** — one `AppScanWorker` (Hilt `CoroutineWorker`) run, in this order:
1. `AppInventoryScanner.scan()` — apps + version history + permission pass (`PermissionAnalyzer`) in one transaction; alerts/notifications after.
2. `UsageMonitor.run()` — usage per app/day, long-term last-used, AppOps raw modes, inactivity alerts, data retention.
3. `BehaviourProfiler.run()` — daily feature vectors, baselines, ML + statistical scoring, unusual-activity alerts.
4. `RiskAssessor.run()` — risk scores (own try-block so it runs even if 2–3 fail).

Scheduling (`ScanScheduler`): hourly periodic unique work (battery-not-low); one-time unique work with
`APPEND_OR_REPLACE`; `requestRefresh()` throttled to every 30 s, called when Dashboard / permission category /
app profile resume (Android doesn't broadcast permission changes); `RootViewModel.onMainShown()` starts the
periodic work + one scan after onboarding; monitoring-switch changes request a scan. Worker skips scheduled runs
before onboarding or while global monitoring is paused (user-requested scans ignore the pause).

**Folder map (main source):**
```
PrivacyGuardianApp.kt, MainActivity.kt
ai/features/BehaviourFeatures.kt        feature schema v1 (12 features), pure builder
ai/anomaly/StatisticalBaseline.kt       baseline stats + one-sided z-score detector (zscore-v1)
ai/litert/ModelInput.kt                 model input normalisation, masked error, guard (= Python)
ai/litert/ModelMetadata.kt              metadata parse + compatibility check
ai/litert/BehaviourAnomalyModel.kt      LiteRT Interpreter loader/scorer (interface + LiteRtBehaviourModel)
ai/profile/BehaviourProfiler.kt, BehaviourJson.kt
ai/risk/RiskEngine.kt, RiskJson.kt, RiskAssessor.kt
data/local/entities/*, dao/*, database/{PrivacyGuardianDatabase, Migrations}
data/repository/{Settings, Application, Alert, Analysis, History}Repository.kt
di/DatabaseModule.kt, MonitoringModule.kt (binds InstalledAppSource, AppEventNotifier, UsageSource, BehaviourAnomalyModel)
domain/model/{DeviceCapabilities, DashboardSummary}.kt, domain/usecase/ObserveDashboardSummaryUseCase.kt
monitoring/apps/{InstalledAppSnapshot, InstalledAppSource, AppInventoryDiff, AppInventoryScanner, PackageChangeReceiver}.kt
monitoring/permissions/{PermissionCatalog, PermissionModels, PermissionDiff, PermissionAnalyzer, PermissionPresentation}.kt
monitoring/usage/{UsageSource, UsageAggregator, AppOpsCatalog, UsageMonitor}.kt
monitoring/work/{AppScanWorker, ScanScheduler}.kt
notifications/{AppEventNotifier, AndroidAppEventNotifier, MonitorAppActionReceiver, NotificationChannels}.kt
security/encryption/KeystoreCipher.kt, security/audit/AuditLogger.kt
ui/theme/*, ui/components/Components.kt, ui/navigation/{Destinations, DeepLinks, RootViewModel, PrivacyGuardianRoot}.kt
ui/screens/{onboarding, dashboard, applications, app_details, permissions, ai_security, alerts, reports, settings}/*
utils/{DeviceCapabilityChecker, SystemSettingsIntents, TimeFormat}.kt
ml/{feature_spec.py, simulate.py, train_autoencoder.py, requirements.txt, README.md}
app/src/main/assets/ml/behaviour_autoencoder.{tflite,json}; app/src/androidTest/assets/ml/golden_cases.json
```

**Navigation:** bottom tabs Dashboard, Apps, AI Security, Alerts, Reports, Settings; routes `app_details/{packageName}`
and `permission_category/{category}`. Reports screen currently reuses `DashboardViewModel` (placeholder until Phase 11).

## 7. Database (Room, **schema version 2**)

17 tables (all FKs to `applications.packageName`, CASCADE; apps are never deleted, removed apps get `isInstalled=false`):
`applications` (+ `lastUsedAt` added in v2: null = never checked, 0 = no use recorded), `app_version_history`,
`permissions` (catalogue: category, isDangerous, protectionLevel, minApiLevel, label; protectionLevel −1 = undefined on device),
`app_permissions` (unique pkg+permission; isDeclared, isGranted, isApplicable, requestFlags), `permission_history`,
`app_usage` (one row per app per local day; foreground ms, opens, foreground-service ms, lastTimeUsed),
`sensitive_operations` (AppOps **mode** changes only, accessTime always null, source APP_OPS_MODE_CHECK),
`behaviour_profiles`, `behaviour_observations` (featureVectorJson: JSON array, null = unavailable),
`anomalies` (method ML_LITERT or STATISTICAL_FALLBACK), `risk_assessments` (factorsJson, ruleScore, mlContribution, engineVersion),
`security_alerts` (unique dedupKey), `network_observations` (unused until Phase 9), `privacy_policies` (Phase 10),
`ai_investigations` (Phase 8), `monitoring_settings` (singleton id=1), `audit_log` (encryptedDetails).

* Migration `MIGRATION_1_2` adds `applications.lastUsedAt`; tested by `MigrationTest` (MigrationTestHelper). No destructive migration.
* Settings defaults: global/permission/usage/AppOps monitoring on, network off, notifyNewApps on, autoMonitorNewApps off,
  inactivity 7 days, retention 90 days, on-device AI on, cloud AI off, onboarding not completed.
* Enums (Room stores names): DataProvenance, VersionEventType (FIRST_SEEN, INSTALLED, UPDATED, REMOVED), PermissionCategory,
  PermissionChangeType, OperationSource, BaselineStatus (LEARNING, ESTABLISHED, INSUFFICIENT_DATA), AnomalyMethod,
  RiskCategory (fromScore: ≥75 CRITICAL, ≥50 HIGH, ≥25 MEDIUM), AlertSeverity (INFO..CRITICAL), AlertCategory
  (NEW_APP_INSTALLED, MONITORING_CHANGED, NEW_SENSITIVE_PERMISSION, PERMISSION_STATE_CHANGED, PERMISSION_OPERATION,
  BACKGROUND_BEHAVIOUR, NETWORK_PATTERN, BEHAVIOUR_ANOMALY, HIGH_RISK_SCORE, INACTIVE_APP, APP_UPDATED), AlertStatus,
  NetworkAttribution, PolicySource, InvestigationStatus, InvestigationEngine (GEMINI_NANO, LOCAL_TEMPLATE, CLOUD_GEMINI), AuditActor.

## 8. What each completed phase delivers

**Phase 1 — Foundation:** Hilt + Compose + Room app; onboarding (3 pages); 6 tabs; Settings (toggles, Usage Access
deep link, notification settings, cloud-AI consent dialog, inactivity/retention steppers, "Delete monitoring history"
with confirmation); Keystore cipher; encrypted audit log for every user/system action; honest capability report.

**Phase 2 — App discovery:** PackageManager inventory (label, version, target/min SDK, system flag, installer,
install/update times); diff → FIRST_SEEN baseline (no alerts on first scan), INSTALLED/reinstall (detects
uninstall+reinstall between scans via firstInstallTime), UPDATED/downgrade, REMOVED; history kept; new-app alert +
notification with "Monitor this app" action; app deep link; Removed filter; Scan now.

**Phase 3 — Permission intelligence:** declared vs granted per app; catalogue with categories/sensitivity/friendly
names (`PermissionCatalog`); "no effect here" rules (undefined on device, WRITE_EXTERNAL_STORAGE target≥30 on API≥30,
READ_EXTERNAL_STORAGE target≥33 on API≥33); change history (newly declared, removed, granted, revoked, applicability);
first scan / fresh installs / upgrade from Phase 2 are baselines; alerts only for monitored apps (new sensitive
permission, MEDIUM+ grant); Sensitive-access dashboard card + per-category app lists; "N allowed" badges.

**Phase 4 — Usage & background:** UsageStatsManager events aggregated per local day (screen time, opens,
foreground-service time API 29+); long-term last used via `queryAndAggregateUsageStats` (365 days); first run backfills
7 days; AppOps **raw** modes for location (while in use) and special access (display over apps, write settings, usage
access, all-files access API 30+) → "Turned on/off"; inactive-app alerts (monitored, sensitive grants); retention
deletes old usage/ops (keeps latest mode per app/op); schema v2 migration.

**Phase 5 — Behaviour profiles:** 12-feature daily vector per installed app per *completed* day; baseline = last 28
non-flagged days, trusted after 7; one-sided z-score (std floors, z ≥ 4 AND minimum absolute increase); flagged days
excluded from baselines; alerts for monitored apps (last 3 days only; MEDIUM if background/permission/setting/network).

**Phase 6 — On-device ML:** TensorFlow 2.22 autoencoder 12→8→4→8→12 trained on **simulated** app-days
(`ml/simulate.py`), exported to `.tflite` (3.6 KB), run with LiteRT Interpreter. Model `ae-v1-sim`, threshold 0.029262
(p99 of simulated validation error). App validates metadata (schema, names, floors, clip) before use; falls back to
statistics if unavailable. ML decides when present; statistics always stored for comparison. Parity test vs Python
golden cases passes. Simulated evaluation (app rule): precision 0.927, recall 0.957, F1 0.942, FPR 7.5%
(statistical F1 0.923); weakness: 41/151 heavy-use days flagged — shown in the app, not tuned away.

**Phase 7 — Risk engine (`rules-v1`):** pure `RiskEngine` with factors (points, reason, evidence source, provenance):
highly sensitive perms 10 each max 25; sensitive perms 4 each max 16; special access on (overlay 12, all files 12,
usage 8, settings 6) max 25; new sensitive perms 30 d 8 each max 16; recently granted 4 each max 8; inactive with
access 10; unknown source / sideloaded (user apps) 6; target SDK <23 15 or <29 6; ≥60 min background with <5 min screen
8; statistical unusual day 10; **ML points max 30 (10 if not flagged)** → model alone never above Medium; network listed
"not assessed". Score = min(100, rules + ML). Scored apps: **user apps + monitored system apps**. New row only when
score/factors change; alert when a monitored app rises into High (MEDIUM alert) / Critical (HIGH alert). UI: profile
Risk card (factors, not-assessed, history), dashboard distribution + highest scores, Applications risk badge + High risk filter.

## 9. Key design decisions and conventions (keep following these)

* **Feature schema v1 order** (shared by Kotlin `BehaviourFeature` and `ml/feature_spec.py`):
  FOREGROUND_MINUTES, LAUNCHES, FOREGROUND_SERVICE_MINUTES, HOURS_SINCE_LAST_USE (cap 720), GRANTED_DANGEROUS_PERMISSIONS,
  PERMISSION_CHANGES, APPOPS_MODE_CHANGES, NETWORK_CONNECTIONS, DISTINCT_DESTINATIONS, KILOBYTES_OUT, VERSION_CHANGED,
  PRIOR_ANOMALIES. Context features (hours since use, version changed, prior anomalies) are not scored statistically.
  Model input: `clip((x−mean)/max(std,floor), −5, 10) / 5`, masked where unavailable. Changing any of this requires
  retraining (`ml\.venv\Scripts\python.exe ml\train_autoencoder.py`) and regenerates golden cases.
* **"Decisive" anomaly row** = ML_LITERT row if the model scored that day, else the STATISTICAL_FALLBACK row. Used
  in every query that calls a day "flagged" (`DECISIVE_AN` / `DECISIVE_A` constants in `AnalysisDao.kt`).
* **Room `@Upsert` pitfall:** with autogenerated ids, upsert on a unique-index conflict updates by primary key, so a row
  with id 0 is NOT updated. Load existing ids and use `@Insert` + `@Update` (done for permissions and usage).
* **Alerts:** always deduplicated by `dedupKey`; `AlertRepository.raise()` returns null for duplicates → never notify
  twice. Notifications only for severity ≥ MEDIUM (security channel) and new-app notifications (new-apps channel).
* **Monitored vs not:** history is recorded for all apps; alerts only for monitored apps (except new-app alerts).
* **Audit log:** user actions as USER, background passes as SYSTEM (`APP_INVENTORY_SCAN`, `USAGE_COLLECTION`,
  `BEHAVIOUR_PROFILING`, `RISK_ASSESSMENT`, `APP_MONITORING_AUTO_ENABLED`, ...).
* **Honest UI wording:** "Granted" = allowed, not used; "Unusual is not harmful"; ML always "trained/evaluated on
  simulated data"; risk = "exposure, not intent"; unavailable things say why.
* Tests: pure logic in `app/src/test` (no org.json there — android.jar stubs); DB/JSON/LiteRT in `app/src/androidTest`
  with in-memory Room and fakes in `ScanTestFixtures.kt` (`FakeAppSource`, `FakeNotifier`, `testScanner`, `testSnapshot`, `perm`).

## 10. Lessons learned / gotchas (already solved — don't reintroduce)

1. Gradle 8.x can't run on Android Studio's JDK 25 → use Gradle 9.9.3 / AGP 9.4.0.
2. Compose 1.13 needs compileSdk 37.1+; Navigation 2.10 needs minSdk 24.
3. Android 8+: install/update broadcasts reach only runtime-registered receivers → runtime receiver + hourly scan.
4. Read another app's AppOps with **`unsafeCheckOpRawNoThrow`** (API 29+). `unsafeCheckOpNoThrow` evaluates
   MODE_FOREGROUND against the app's current state and returns "ignored" when it's not on screen (caught live on Chrome).
5. Special-access grant *flags* are not the user setting; only AppOps modes are. "Install unknown apps" has no public
   OPSTR → shown as not readable.
6. room-testing 2.8.5 crashes with AbstractMethodError on kotlinx-serialization 1.7.3 → constraint to 1.8.1.
7. `catch (_: ...)` isn't allowed in Kotlin → name it `e`.
8. Nested Scaffold double status-bar inset → `consumeWindowInsets(innerPadding)` on the NavHost.
9. WorkManager runs a periodic job immediately on first enqueue; WorkInfo lists include old chain entries → report
   scan results from in-memory `lastReport` StateFlows, not WorkInfo output.
10. LiteRT has no 32-bit x86 native lib → model Unavailable there, statistical fallback decides. Debug APK ≈40 MB (3 ABIs).
11. PowerShell 5.1: `Set-Content` writes ANSI by default — use `-Encoding utf8`; don't use `2>&1` with native exes in conditions.

## 11. Remaining phases (8–12) — plan from the architecture

**Phase 8 — AI investigation agent** (`ai/agent`, `ai/investigation`, `ai/gemini`):
* Kotlin orchestrator with **typed, read-only tools**: GetAppDetails, GetPermissionHistory, GetUsage, GetAnomalies,
  GetNetworkMetadata (will report unavailable), GetRiskScore, RequestRescan (only enqueues WorkManager).
* **Deterministic planner** chooses tools from the trigger type (alert category or USER_REQUEST); every finding has
  `evidenceSource`, `evidenceIds`, `confidence`; fields Android doesn't expose go to `unavailableEvidenceJson`.
* Stored in `ai_investigations` (status PENDING/RUNNING/COMPLETED/FAILED, engine).
* **Narrator:** Gemini Nano via ML Kit GenAI when `checkFeatureStatus` says available, else a **template narrator**.
  Prompt contains only the findings JSON; output post-checked (may only mention permissions present in the evidence).
  Verify current ML Kit GenAI artifact/API versions before use (don't guess).
* Optional cloud (Firebase AI Logic) only after consent; consent dialog already lists what would be sent
  (package name, permission names, risk factors/scores — no usage timelines, no IPs). Needs INTERNET permission; keep off by default.
* UI: start investigation from an app profile / alert; show findings with sources; AI Security tab "Investigations" list exists.

**Phase 9 — VPN network monitoring:** optional local `VpnService` started only by the user (Android VPN consent
dialog), foreground service, **metadata only** (destination address/port, protocol, bytes, DNS name if observed);
never decrypt HTTPS; per-app attribution only where Android allows (e.g. `ConnectivityManager.getConnectionOwnerUid`
on API 29+, else PARTIAL/DEVICE_WIDE); fill `network_observations`; enables network features (set
`networkMonitoringEnabled`), network risk factor, NETWORK_PATTERN alerts. Settings card currently says "Inactive · not in this build".

**Phase 10 — Privacy intelligence:** privacy policy per app (user-provided text or fetched URL — fetching needs
INTERNET and must be user-initiated), policy text encrypted with Keystore, extract statements / mentioned permissions,
compare declared permissions vs policy, AI summary labelled as such (`privacy_policies` table exists).

**Phase 11 — Alerts & reports:** full alert management (filter, review, dismiss, details with evidence), Reports tab
(currently a placeholder reusing the dashboard): per-app and device reports, export (encrypted file / share sheet),
history views.

**Phase 12 — Testing & evaluation:** labelled `SIMULATED_TEST` evaluation inside the app or scripts: rules-only vs
ML-only vs combined → precision, recall, F1, FPR, latency, inference time; consolidate unit/instrumentation tests;
final documentation for the report.

## 12. Workflow the assistant has followed each phase (keep it)

1. Show a short plan, review existing code, check real versions online when adding libraries (Maven/pip), never guess APIs (inspect AARs with `javap` if unsure).
2. Implement pure logic separately from Android code; write unit tests + instrumentation tests.
3. Build (no warnings), run unit tests, boot emulator, run connected tests, install the APK and verify live
   (screenshots via `adb shell screencap`), fix anything wrong found live, restore emulator changes.
4. Bump `versionCode`/`versionName`, update `README.md` (phase files, permissions, what works, limitations) and
   `docs/ARCHITECTURE.md`, then give the end-of-phase report and ask before starting the next phase.
5. Nothing has been committed to Git; ask the user before initialising a repo or committing.
