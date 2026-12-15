# Privacy Guardian — Phase 11 (Alerts & Reports)

Architecture, database design, AI design and Android limitations: see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
Model training, data and evaluation: see [ml/README.md](ml/README.md).

## How to open and run

Verified on Android Studio 2026.2.3 (bundled JDK 25): AGP 9.4.0, Gradle 9.9.3, Kotlin 2.4.21, LiteRT 2.4.2,
ML Kit GenAI Prompt API 1.0.0.

1. Android Studio → **File › Open** → select the `PrivacyGuardian` folder (the one containing `settings.gradle.kts`).
2. Studio uses the Gradle wrapper (`gradlew`, Gradle 9.9.3) and its bundled JDK; let it sync.
   SDK Platform 37.2 is downloaded automatically on the first build if it is missing.
3. **Build › Make Project**, then run the `app` configuration on a device or emulator (Android 7.0 / API 24+).
4. If Studio offers to upgrade AGP/Kotlin later, upgrade Kotlin, KSP and Hilt together and re-run the tests.

The trained model is already in `app/src/main/assets/ml/`; Python is only needed to retrain it (see `ml/README.md`).

### Tests
* Unit tests: right-click `app/src/test` › Run, or `./gradlew testDebugUnitTest` (97 tests)
* Instrumentation tests (device/emulator needed): `./gradlew connectedDebugAndroidTest` (55 tests)

### Trying Phase 11 by hand
1. **Alerts**: status chips with counts (Active / New / Reviewed / Dismissed / All), severity chips (Any / Medium+ /
   High+), a chip per category present; **Mark all reviewed**; Dismiss / **Restore**; **Details** opens the alert page
   (evidence and where it comes from, observed or inferred, what it means, what you can do, its investigation,
   status actions including "Mark as new").
2. **Reports** tab: choose 7 / 30 / 90 days; the device report is shown section by section (the same content that is
   exported), followed by shortcuts to per-app reports. Each app's profile has a **Report** button too; app reports
   leave network destinations out unless you switch them on.
3. **Export**: **Save encrypted** (password ≥ 10 characters, never stored → `.pgreport`), **Save PDF** (warned: not
   encrypted) or **Share as text** (warned: leaves the app). Files go where you choose in Android's file picker.
4. On a computer: `java tools/DecryptReport.java report.pgreport out.json` (JDK 11+, no libraries; asks for the password).

### Trying Phase 10 by hand
1. Open an app's profile › **Privacy policy › Add privacy policy**.
2. Either enter the policy's **https** address and tap **Fetch and analyse** (the only time Privacy Guardian contacts
   a server itself, and only for that address), or **paste the text** and tap **Analyse pasted text**.
3. The policy page shows: a **summary** (labelled: Gemini Nano on device, or "automatic summary from keyword
   analysis"), **the app's permissions vs the policy** (Mentioned with the quoted sentence / Not mentioned), data types
   the policy mentions without a matching permission, and **what the policy talks about** (sharing, selling,
   advertising, retention, rights, children, security, transfers) with the first matching sentence each.
4. **Investigate now** on the app adds a policy finding (gaps, or "mentions the app's sensitive data types").
5. **Replace policy** / **Delete** on the same page.

### Trying Phase 9 by hand
1. **Settings › Network monitoring (local VPN) › Start network monitoring.** Android shows its own "Connection
   request" dialog; after **OK** the key icon appears and the card shows open/recorded connections.
2. Use the phone normally. Every 30 s finished connections are written to the database.
3. Open an app's profile › **Network (last 7 days)**: connections, destinations, bytes, busiest destinations with
   DNS names, and how much of the week monitoring actually ran.
4. **Investigate now** on that app: the network finding lists real destinations and says when coverage was partial.
5. **Stop network monitoring** on the same card (or the notification's Stop action). Android may also stop it when
   another VPN starts; the card then says so.

### Trying Phase 8 by hand
1. Open any app's profile (on the emulator, e.g. Chrome) and scroll to **AI investigation › Investigate now**.
   The investigation screen opens and fills in within a second.
2. It shows: the **summary** (and which engine wrote it), every **finding** with its source table, record ids,
   observed/inferred label and confidence, what **could not be checked** and why, **what you can do** (buttons only
   open Android settings), and the **steps the agent ran**.
3. On **Alerts**, each app alert has an **Investigate** button; it reuses the alert's investigation if one exists.
4. New **Medium-or-higher** alerts for **monitored** apps are investigated automatically after each scan.
5. **AI Security** lists all investigations and shows the real Gemini Nano status reported by AICore.

## What the app does so far (Phases 1–11)

| Phase | Feature |
|---|---|
| 1 | Room database (encrypted audit log, Keystore), onboarding, 6-tab UI, settings, honest capability report |
| 2 | Installed-app inventory, install / update / downgrade / removal history, new-app notifications with "Monitor this app" |
| 3 | Declared vs granted permissions, "no effect here" rules, permission change history, sensitive-access overview, alerts |
| 4 | Usage per app and day, foreground-service time, last used, inactive apps with grants, AppOps modes, data retention |
| 5 | Daily 12-feature behaviour vectors, per-app baselines, statistical deviation scores, unusual-activity alerts |
| 6 | On-device LiteRT autoencoder (trained on simulated data), ML-first decisions with statistical fallback, parity-tested |
| 7 | Explainable 0–100 risk score per app from stated factors, ML share capped at 30, history and high-risk alerts |
| 8 | Evidence-bound investigation agent: deterministic planner, typed read-only tools, findings with sources, Gemini Nano or template explanation with an output guard |
| 9 | Optional user-started local VPN: per-app connection metadata (IPv4 TCP/UDP, DNS names encrypted), coverage-aware network features, `rules-v2` network factor, NETWORK_PATTERN alerts, network findings in investigations |
| 10 | Privacy intelligence: user-provided policy (pasted or fetched over HTTPS on request), encrypted storage, keyword analysis (`policy-v1`) of data types and practices with quoted evidence, permissions-vs-policy comparison, labelled summary (Gemini Nano with guard, or template), policy tool in investigations |
| 11 | Alert management (filters, detail page with evidence origin, restore, mark all reviewed), device and per-app reports for 7/30/90 days with a history timeline, export as password-encrypted file (PBKDF2 + AES-256-GCM), PDF or shared text, PC decryption tool |

## How alerts and reports work (Phase 11)

* **Alerts:** all alerts stay stored (dismissed ones too) until "Delete monitoring history". Filtering is pure
  (`AlertPresentation`); each category maps to its evidence origin and provenance (e.g. permission alerts:
  PackageManager flags, observed; anomaly and risk alerts: analysis, inferred). Status changes are audited.
* **Reports:** `ReportRepository` reads a snapshot (device: apps, coverage, latest risk per assessed app, sensitive
  access, installs/updates/removals and permission changes, alerts, flagged days, network totals, investigations,
  policy gaps, timeline; app: the investigation agent's own read-only tools + alerts + latest investigation +
  timeline). The pure `ReportBuilder` turns it into sections with observed/inferred tags and a "not available"
  list; `ReportRender` makes text and JSON; `ReportExporter` makes PDFs (`PdfDocument`, A4, wrapped text, page
  footers). Reports are generated on demand and never stored.
* **Encrypted export (`ReportCrypto`):** the Keystore key cannot leave the phone, so exports use a password:
  PBKDF2-HMAC-SHA256 (SHA1 on Android 7, where SHA256 is unavailable), 210,000 iterations, 16-byte salt →
  AES-256-GCM with a 12-byte IV; the JSON header line is authenticated as associated data. The password is kept only
  in memory (not in saved UI state) until the file location is chosen, then wiped.
* **Privacy defaults:** device reports never include network destinations; app reports include them only when the
  user switches it on. Each export (encrypted / PDF / share) writes an audit entry without the report content.

## How privacy intelligence works (Phase 10)

* **Source:** Android gives apps no access to other apps' privacy policies or store listings, so the user supplies
  it: an https address (fetched once, when they tap Fetch: HTTPS only, 2 MB cap, 15 s timeouts, no cookies, generic
  User-Agent, redirects only to HTTPS) or pasted text. HTML is reduced to text (scripts/styles/markup removed).
* **Storage:** policy text and extracted sentences are encrypted with the Keystore AES-GCM key
  (`encryptedPolicyText`, `extractedStatementsJson`); only the list of data types/practices, word count and the
  summary are stored in clear (`mentionedPermissionsJson`, `aiSummary`). If the Keystore fails, nothing is stored.
* **Analysis `policy-v1` (pure, deterministic):** sentences are matched against whole-word keyword lists for 13 data
  types (location, camera, microphone, contacts, SMS, calls, calendar, files, health, activity, nearby devices,
  device identifiers, usage data) and 8 practices (sharing, selling, advertising, retention, rights, children,
  security, international transfer). Every result points at the sentence it came from.
* **Comparison:** each declared permission of medium/high sensitivity is mapped to a data type; "Not mentioned"
  means no sentence matched, not that the app hides anything. Computed live, so it follows permission changes.
* **Summary:** Gemini Nano (on device, only when AICore says available, user-initiated) from the facts plus at
  most 8 quoted sentences, checked by the Phase 8 `NarrationGuard`; otherwise the deterministic template.
  Texts under 400 words are flagged "may be partial" (overview pages, JavaScript-rendered pages).
* **Agent:** new read-only tool `GET_PRIVACY_POLICY` (user requests, high-risk, permission and new/updated-app
  triggers) reads only the stored topics, never the policy text: POLICY_GAPS / POLICY_COVERS / POLICY_SELLING /
  POLICY_SHORT / POLICY_UNCLEAR findings (inferred, medium confidence); "no policy added" is listed as not available.

## How network monitoring works (Phase 9)

```
app ──packets──▶ VPN interface (Android) ──▶ PacketRelay (Privacy Guardian, user space)
                                                │  parses IPv4 + TCP/UDP headers only
                                                │  opens its own protected socket per connection ──▶ internet
                                                │  writes replies back as packets
                                                ▼
                              FlowRecorder: app UID (getConnectionOwnerUid, API 29+), address, port,
                              protocol, payload bytes in/out, start/end, DNS name from relayed DNS answers
                                                ▼  every 30 s
                              network_observations (DNS name Keystore-encrypted) + vpn_sessions heartbeat
```

* **Started only by the user** after Android's VPN consent dialog (or Always-on VPN set by the user in Android
  settings). Foreground service of type `systemExempted` with a Stop action; Privacy Guardian itself is excluded
  from the VPN, so its own traffic never passes through it.
* **Metadata only.** Payload bytes are copied unchanged; TLS is never terminated or decrypted; nothing is blocked.
  DNS messages are parsed only for the question name and IPv4 answers.
* **Attribution:** `EXACT_UID` when Android names one installed app as the owner; `PARTIAL` for shared/system UIDs;
  `DEVICE_WIDE` when Android cannot tell (always on Android 9 and older). Only `EXACT_UID` rows count for an app.
  DNS lookups (port 53) are stored but not counted as connections or destinations.
* **Coverage, not guesses:** `vpn_sessions` (schema v3) records when monitoring ran. Network features, the risk
  factor and network alerts use a day only if monitoring covered **all** of it; otherwise they stay "unavailable".
* **Risk `rules-v2`:** + "Sends data without being used" (8 points): ≥ 5 MB sent on a fully monitored day with
  < 5 min on screen. The engine version change creates one new assessment per app.
* **NETWORK_PATTERN alert (Medium):** same rule, monitored apps only, once per app and day.
* **Retention:** network rows and ended sessions follow the data-retention setting; "Delete monitoring history"
  deletes them too.

## How the investigation agent works (`plan-v1`)

```
trigger (USER_REQUEST or alert category)
   → InvestigationPlanner (fixed table, no AI)       → ordered list of tools
   → InvestigationTools (read Privacy Guardian's DB)  → evidence snapshots
   → FindingRules (pure)                              → findings: source table, record ids, observed/inferred, confidence
                                                        + "could not be checked" items
   → Recommender (pure)                               → suggestions (open Android settings only)
   → Narrator: Gemini Nano if AICore says AVAILABLE, text checked by NarrationGuard; otherwise TemplateNarrator
   → ai_investigations row (status, engine, JSON) + audit log entry (actor AGENT)
```

| Tool | Reads | Used for triggers |
|---|---|---|
| GET_APP_DETAILS | `applications`, `app_version_history` | always first |
| GET_PERMISSION_HISTORY | `app_permissions`, `permissions`, latest AppOps modes, `permission_history` (30 days) | user, permission alerts, behaviour, high risk, inactive, new/updated app |
| GET_USAGE | `app_usage` (7 days), last used, Usage Access state | user, permission, behaviour, high risk, inactive |
| GET_ANOMALIES | `behaviour_profiles`, `anomalies` + `behaviour_observations` (14 days) | user, behaviour, network, high risk |
| GET_NETWORK_METADATA | `network_observations` (reports "not active" in this build) | user, behaviour, network, high risk |
| GET_RISK_SCORE | latest two `risk_assessments` | always last |
| REQUEST_RESCAN | — (enqueues the normal WorkManager scan) | only user-started investigations whose records are > 1 h old |

**Confidence**: high = read from Android or computed deterministically from it; medium = statistical inference (or ML
confirmed by statistics); low = ML model (trained on simulated data) without statistical agreement.

**Narration guard** — Gemini Nano's text is rejected (and the template used) if it mentions a permission no finding
names, uses a number that is not in the evidence, claims Privacy Guardian changed/blocked/removed anything, or
calls the app malware/spyware. The prompt contains only the findings JSON (titles, details, observed/inferred,
confidence) and the unavailable items — no record ids, tables, usage timelines or other apps.

## Phase 11 files

| Path | Status | Purpose |
|---|---|---|
| `domain/model/AlertPresentation.kt` | new | alert filters, counts, category labels, evidence origin (pure) |
| `domain/report/ReportModel.kt`, `ReportBuilder.kt`, `ReportRender.kt` | new | report model, device/app builders, text and JSON rendering (pure) |
| `security/encryption/ReportCrypto.kt` | new | password-based export encryption (pure JVM crypto) |
| `data/repository/ReportRepository.kt` | new | report snapshots and timeline from the database |
| `data/export/ReportExporter.kt` | new | share intent, PDF rendering, encrypted file writing, audit entries |
| `ui/screens/alerts/*` | changed / new | filter chips, restore, mark all reviewed; `AlertDetailScreen` + ViewModel |
| `ui/screens/reports/*` | rewritten / new | Reports tab, app report screen, export actions, preview |
| `data/local/dao/*`, `data/repository/AlertRepository.kt`, `InvestigationRepository.kt` | changed | queries for all alerts, periods, timelines |
| `ui/navigation/*`, `ui/screens/app_details/AppDetailsScreen.kt` | changed | alert and app-report routes, Report button |
| `tools/DecryptReport.java` | new | decrypts `.pgreport` files on a computer (JDK only) |
| `docs/samples/sample-device-report-emulator.pdf` | new | PDF exported on the emulator (emulator data, not a real phone) |
| `app/src/test/.../ReportLogicTest.kt` | new | 5 unit tests (writes a sample `.pgreport` for the Java tool) |
| `app/src/androidTest/.../ReportsTest.kt` | new | 2 device tests |

No schema change, no new permissions (export uses the Storage Access Framework, which needs none).

## What works in Phase 11 (verified on the API 37 emulator)
* A real "Chrome was granted Microphone" alert (from `pm revoke`/`pm grant`): chips showed Active 1 / New 1;
  **Medium+** showed "No alerts match these filters"; **Dismiss** → Dismissed 1; **Restore** → New 1;
  **Mark all reviewed** → Reviewed 1. The detail page showed "Observed · PackageManager permission flags".
* Reports tab built the 30-day device report (264 apps, Chrome 16/100, 12 sensitive-access categories, the alert).
* **Save encrypted** → Android's file picker → `privacy-guardian-device-2026-12-14.pgreport` (7.8 KB). On the PC,
  `java tools/DecryptReport.java` with the password produced the JSON report (10 sections, the Chrome alert); the
  file contains no app names in clear; a wrong password is rejected.
* **Save PDF** → a 2-page A4 PDF (rendered on Windows to check the layout; copy in `docs/samples/`).
* Device tests: mark all reviewed / dismiss / restore with audit; report data from seeded apps (install event,
  High-risk alert, score 62 in the app report, timeline); JSON parses with org.json; PDF starts with `%PDF-`;
  encrypted file written through a Uri decrypts back to the identical JSON.
* Fixed during verification: the device report showed "Gemini Nano: not checked yet" because it read a cached
  status; it now asks AICore when the report is built.

## Known limitations of Phase 11
* Reports are snapshots built on demand; there is no scheduled or stored report history (the timeline and the
  existing per-app histories serve as history views).
* PDF and shared text are **not encrypted** (the app warns before both). Only `.pgreport` files are protected, and
  only as well as the chosen password; it cannot be recovered.
* Per-app usage and network sections cover the last 7 days regardless of the chosen period (same tools as the agent).
* PDF layout is plain (text only, no charts). "Share as text" depends on the receiving app.
* Alert notifications still open the app, not the specific alert page.

## Phase 10 files

| Path | Status | Purpose |
|---|---|---|
| `ai/privacy/PolicyText.kt` | new | HTML → text, entity decoding, sentences, word count (pure) |
| `ai/privacy/PolicyAnalyzer.kt` | new | data topics, practices, analysis, permission comparison, template summary (pure) |
| `ai/privacy/PolicyJson.kt` | new | stored formats (encrypted analysis, plain topic list) |
| `ai/privacy/PolicyFetcher.kt` | new | HTTPS-only fetch with limits; URL / content-type / charset checks |
| `ai/privacy/PolicyIntelligence.kt` | new | store (encrypt), analyse, summarise (Nano + guard or template), delete, observe |
| `ui/screens/policy/*` | new | add / fetch / paste, analysis page |
| `ai/investigation/*`, `ai/agent/*` | changed | `GET_PRIVACY_POLICY` tool, policy findings and recommendation |
| `data/local/dao/AnalysisDao.kt` | changed | policy get / delete |
| `ui/screens/app_details/*`, `ui/navigation/*`, `settings/SettingsScreen.kt`, `di/AgentModule.kt`, `AndroidManifest.xml` | changed | policy card, route, wording, fetcher binding |
| `app/src/test/.../PolicyLogicTest.kt`, `InvestigationLogicTest.kt` | new / changed | 9 unit tests (+ planner update) |
| `app/src/androidTest/.../PolicyIntelligenceTest.kt`, `PolicyFixtures.kt` | new | 4 device tests with a fake fetcher and fake Gemini Nano |

No schema change (`privacy_policies` was in the original design). **No new permissions** (INTERNET exists since
Phase 9; the only new use is the user-requested policy fetch).

## What works in Phase 10 (verified on the API 37 emulator)
* Fetching `https://www.google.com/chrome/privacy/` stored **163 words** (an overview page): the template honestly
  reported every Chrome permission as "Not mentioned"; this led to the "short text: may be partial" warning added
  for texts under 400 words.
* Fetching the full Google privacy policy (`policies.google.com/privacy`) stored **9,143 words / 476 sentences**;
  all 4 Chrome permissions (approximate/precise location, microphone, camera) were "Mentioned" with the matching
  quoted sentence; practices listed with counts and first sentences.
* Real text exposed keyword false positives — "sale of assets" (merger) and "devices sold by" counted as selling,
  "keep your browsing private" as retention, a merger clause as international transfer. Keywords were tightened and
  regression tests added; after re-fetching, those matches were gone.
* **Investigate now** on Chrome added "Policy mentions the app's sensitive data types" (inferred, medium) with
  source `privacy_policies`; no crashes in logcat.
* Device tests: fetched HTML stored encrypted (text and sentences unreadable in the DB, decrypts correctly, scripts
  dropped), topics in clear; http address refused without any request; fetch failure and too-short text store
  nothing; Gemini Nano text used only when it passes the guard and the prompt never holds the whole policy; an
  investigation reports "no policy" before and POLICY_GAPS (Camera) + selling mention after; delete removes it.

## Known limitations of Phase 10
* **Keyword analysis, not understanding.** It finds mentions, not meaning: negations ("we do not sell") still
  count as a mention of selling (shown in context), and wording outside the lists is missed. Not legal advice.
* Pages that build their text with JavaScript, PDFs and non-English policies are not handled (paste English text instead).
* The user must find the policy address; Android exposes no store listing data to apps.
* A policy says what a company *claims*; it is never evidence of what the app actually does, and the UI says so.
* Gemini Nano summaries remain unverified on real hardware (emulator has no AICore model; template used).

## Phase 9 files

| Path | Status | Purpose |
|---|---|---|
| `services/vpn/packet/Packets.kt` | new | IPv4/TCP/UDP parse + build, checksums, 32-bit sequence arithmetic (pure) |
| `services/vpn/packet/DnsMessage.kt` | new | DNS question name + A answers, compression-safe (pure) |
| `services/vpn/FlowRecorder.kt` | new | flow ledger, DNS cache, attribution rules, coverage maths (pure) |
| `services/vpn/PacketRelay.kt` | new | user-space TCP/UDP relay over NIO with protected sockets |
| `services/vpn/PrivacyVpnService.kt` | new | `VpnService`: builder, foreground notification, 30 s flush, sessions, revoke handling |
| `services/vpn/NetworkMonitorController.kt` | new | start/stop, consent intent, live state for the UI |
| `data/repository/NetworkMonitorRepository.kt` | new | sessions, flow storage (encrypted names), coverage, per-app summaries |
| `monitoring/network/NetworkAnalyzer.kt` | new | NETWORK_PATTERN alerts, retention, dangling-session clean-up |
| `data/local/entities/ObservationEntities.kt`, `database/*`, `dao/ObservationDao.kt`, `dao/SystemDao.kt`, `di/DatabaseModule.kt` | changed | `vpn_sessions` (schema **v3**, `MIGRATION_2_3`), network queries |
| `ai/risk/RiskEngine.kt`, `RiskAssessor.kt` | changed | `rules-v2`, network factor on fully monitored days |
| `ai/profile/BehaviourProfiler.kt` | changed | network features only for fully covered days |
| `ai/agent/InvestigationTools.kt`, `ai/investigation/*` | changed | network tool: coverage, top destinations |
| `monitoring/work/AppScanWorker.kt`, `data/repository/HistoryRepository.kt` | changed | network pass; history deletion includes sessions |
| `ui/screens/settings/*`, `ui/screens/app_details/*`, `utils/DeviceCapabilityChecker.kt`, `notifications/NotificationChannels.kt` | changed | start/stop card, per-app Network card, capability, notification channel |
| `AndroidManifest.xml` | changed | VPN service, INTERNET + ACCESS_NETWORK_STATE back, FGS permissions, ML Kit log backend removed |
| `app/src/test/.../VpnLogicTest.kt`, `RiskEngineTest.kt` | new / changed | 14 + 1 unit tests |
| `app/src/androidTest/.../NetworkMonitorTest.kt`, `MigrationTest.kt` | new / changed | 6 + 1 device tests (incl. relay over pipes against local sockets) |

## Permissions (Phase 9)
* `INTERNET` — the relay re-sends other apps' traffic through its own sockets. Privacy Guardian contacts no
  server of its own and is excluded from its VPN.
* `ACCESS_NETWORK_STATE` — reads the current network's DNS servers so monitoring keeps the user's resolver.
* `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` — ongoing notification while the VPN runs
  (Android accepted type `systemExempted` for the user-approved VPN on API 37).
* `BIND_VPN_SERVICE` protects the service (only the system can bind it).
* ML Kit's log upload backend (`datatransport` "cct") is **removed from the manifest**; on the emulator its log
  attempts end with "Transport backend 'cct' is not registered" in Privacy Guardian's process.

## What works in Phase 9 (verified on the API 37 emulator)
* **Start** showed Android's real "Connection request" dialog; after OK the key icon appeared, the card showed
  "Active", and `dumpsys` showed the service in the foreground with type `systemExempted`.
* **Connectivity unchanged:** the same HTTP request returned the identical 931-byte `200 OK` with and without the
  VPN; Chrome downloaded ~800 KB through it; TLS (TCP 443) and QUIC (UDP 443) flows passed in both directions.
* **Attribution:** of 32 recorded connections, 26 were tied to one app (Chrome, Play Store, Google Play services,
  shell), 1 to a shared UID, 5 could not be attributed by Android (shown as such). DNS lookups were attributed to the
  app that made them; 23 of 32 rows carried an (encrypted) DNS name.
* Chrome's **Network card** listed `edgedl.me.gvt1.com` (787 KB down), `update.googleapis.com`, `www.google.com`,
  with "monitoring ran under 1% of the period". **Investigate now** added "Network activity recorded … Busiest:
  optimizationguide-pa.googleapis.com, accounts.google.com … lower bound".
* **Stop** removed the VPN (key icon gone), ended the session (`USER_STOPPED`) and kept the recorded rows.
* Device tests: relay TCP handshake/data/close and UDP round trip against local sockets with valid checksums, refused
  connection → RST; attribution levels, encrypted names, DNS lookups not counted; coverage and dangling sessions;
  network alert only on a covered day for a monitored app with low use (deduplicated); migration 1→3.
  The relay test was run three times in a row without failure.

## Known limitations of Phase 9
* **IPv4 TCP and UDP only.** IPv6 is not routed into the VPN (not seen, not affected); other IPv4 protocols such as
  ICMP ping are dropped while monitoring runs.
* **Simplified TCP**: no retransmission (the app-side link is local), no window scaling offered; built for metadata
  recording, not tuned for throughput. Long-lived idle connections are reset after 2 h of silence.
* **Attribution needs Android 10+** (`getConnectionOwnerUid`); on Android 7–9 every row is `DEVICE_WIDE` and no
  per-app numbers are shown. Some QUIC flows were not attributable even on API 37.
* Connections still open when the process is killed are not recorded; the session then ends at its last heartbeat.
* Only one VPN can be active: starting this replaces the user's other VPN (Android warns).
* Network features, the network risk factor and alerts need a **fully monitored day**; with monitoring only on for
  short periods they stay "unavailable", by design.
* Byte counts are payload bytes (no headers). DNS-over-TLS/HTTPS hides names; such destinations show as addresses.
* Thresholds (5 MB with < 5 min on screen) are a documented design choice, not a standard.
* Not verified on a physical phone; battery cost of running the VPN all day was not measured.

## Phase 8 files

| Path | Status | Purpose |
|---|---|---|
| `ai/investigation/InvestigationModels.kt` | new | tools, trigger, finding, confidence, evidence snapshots, outcome (pure) |
| `ai/investigation/InvestigationPlanner.kt` | new | deterministic plan per trigger; rescan rule |
| `ai/investigation/FindingRules.kt` | new | evidence → findings / unavailable items (pure) |
| `ai/investigation/Recommender.kt` | new | suggestions only (pure) |
| `ai/investigation/Narration.kt` | new | template narrator, prompt builder, narration guard (pure) |
| `ai/investigation/InvestigationJson.kt` | new | stored JSON formats (org.json) |
| `ai/agent/InvestigationTools.kt` | new | the typed tools over Room; `UsageAccessProbe`, `RescanRequester` |
| `ai/agent/InvestigationAgent.kt` | new | orchestrator, automatic runs, narration choice, audit |
| `ai/gemini/GeminiNanoModel.kt` | new | ML Kit GenAI Prompt API wrapper (API 26+, AICore status, 45 s timeout) |
| `di/AgentModule.kt` | new | binds language model, usage-access probe, rescan requester |
| `data/repository/InvestigationRepository.kt` | new | investigation flows for the UI |
| `ui/screens/investigation/*` | new | investigation detail screen + ViewModel |
| `data/local/dao/AnalysisDao.kt`, `ApplicationDao.kt`, `PermissionDao.kt`, `ObservationDao.kt`, `SystemDao.kt` | changed | per-app suspend reads, investigation queries |
| `monitoring/permissions/PermissionCatalog.kt` | changed | `all()` for the guard |
| `monitoring/work/AppScanWorker.kt` | changed | automatic investigations after risk |
| `ui/screens/app_details/*`, `alerts/*`, `ai_security/*`, `settings/SettingsScreen.kt`, `ui/navigation/*` | changed | investigate buttons, list, route, real Nano status, cloud wording |
| `utils/DeviceCapabilityChecker.kt` | changed | Gemini Nano capability from AICore |
| `AndroidManifest.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml` | changed | ML Kit dependency, network permissions removed, minSdk override |
| `app/src/test/.../InvestigationLogicTest.kt` | new | 19 unit tests |
| `app/src/androidTest/.../InvestigationAgentTest.kt` | new | 6 device tests |

No schema change (`ai_investigations` was in the original design).

## Permissions (Phase 8)
* **New, from ML Kit GenAI:** `com.google.android.apps.aicore.service.BIND_SERVICE` (bind to Android's AICore
  system service that runs Gemini Nano) and a `<queries>` entry for `com.google.android.aicore`.
* In Phase 8 ML Kit's `INTERNET` / `ACCESS_NETWORK_STATE` were stripped; **Phase 9 restores both** for the VPN relay
  and instead removes ML Kit's log upload backend (see "Permissions (Phase 9)").
* ML Kit GenAI declares minSdk 26; `tools:overrideLibrary` keeps the app at minSdk 24 and the code never touches
  ML Kit GenAI below API 26.

## What works in Phase 8 (verified on the API 37 emulator)
* **Investigate now** on Chrome: completed in about 25 ms of tool time; "2 sensitive permissions allowed:
  Approximate location, Precise location" with `app_permissions #1631, #1613`; 5 "could not be checked" items
  (permission-use history, denied requests, behaviour baseline still learning, network monitoring off, risk score not
  computed for an unmonitored system app); recommendations; all 6 steps listed as read-only.
* Real AICore check on the emulator: **"This device does not support Gemini Nano"** → template narrator, stated on screen.
* Monitoring Chrome + `pm grant RECORD_AUDIO` produced a real **Low** "Chrome was granted Microphone" alert; it was
  *not* auto-investigated (Medium+ only). **Investigate** on that alert ran the 4-tool permission plan, linked
  `security_alerts #1` and `permission_history #1`, and showed the risk rising 8 → 16.
* No crashes in logcat; merged manifest has no INTERNET permission.
* Device tests: findings point at the real permission and risk rows; unavailable items are deduplicated; a stale
  user request queues exactly one rescan and automatic runs none; Nano text naming a permission no finding names is
  rejected (template used); valid Nano text is used and the prompt holds no table names or ids; a new Medium alert of
  a monitored app is investigated once, reused by the alert button, and skipped when on-device AI is off; unknown
  apps are refused; interrupted rows are closed.

## Known limitations of Phase 8
* **Gemini Nano path not verified on real hardware.** The emulator has no AICore model, so only the status check and
  the fallback were exercised live. The generation call follows the inspected ML Kit 1.0.0 API and is covered with a
  fake model in tests. Nano runs only on supported devices, only when the model is already downloaded (the app never
  starts the download) and only while Privacy Guardian is on screen — automatic investigations always use the template.
* The narration guard is a conservative filter (permission names, numbers, action/intent claims). It cannot prove a
  sentence is faithful; it is designed to reject rather than accept doubtful text.
* **Cloud AI is not configured** (no Firebase project). The consent toggle remains; nothing is sent.
* Findings can only be as good as the stored evidence: permission *use* history and denied requests are never
  available, and network activity only for periods the Phase 9 monitor ran; all are listed as such.
* APK grew from about 40 MB to 41.9 MB (ML Kit + datatransport).
