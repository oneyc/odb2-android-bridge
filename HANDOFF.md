# Handoff — OBD Android Bridge (`odb2-android-bridge`)

> Portable status summary for continuing this project in another chat window.
> Last updated: 2026-12-10. Branch: `main`.

## 1. What this project is

Android app that reads live OBD‑II PIDs from a **vLinker MC+** dongle over **Bluetooth Classic (SPP)** and streams telemetry to a self-hosted **TorqueDash-Next** dashboard (Express + TimescaleDB + React). No Torque Pro app required.

- **First milestone:** real RPM from vLinker MC+ → TorqueDash-Next → visible on dashboard.
- **Full spec:** [`PLAN_ANDROID_BRIDGE.md`](./PLAN_ANDROID_BRIDGE.md) (authoritative — read it first).
- **Repo:** https://github.com/oneyc/odb2-android-bridge.git
- **Local path:** `/Users/wan-yc/Documents/odb2-android-bridge`

### Fixed decisions
- Language: **Kotlin** (Greenfield Android; plan interfaces are Kotlin).
- Package / namespace / appId: `com.oneyc.obdbridge`.
- `minSdk 24`, `target/compileSdk 34`, Gradle 8.7, AGP 8.3.0, Kotlin 1.9.23, JDK 17.
- Backend upload for MVP: `GET /api/upload` with `Authorization: Bearer <token>` (POST batch is v2, deferred).
- Single-frame integrity: UUID `frameId`, UUID stable `sessionId`, UTC timestamps, GPS nullable.
- GPS rejection: older than 30 s; accuracy threshold default **50 m** (needs one consistent rule — see issues).
- Polling default 2 Hz; GPS 1 Hz independent.
- OBD lib: use Bluetooth Classic SPP directly; `obd-java` deferred (JitPack repo already configured).

## 2. Git history

| Commit | Summary |
|--------|---------|
| `cb4b97c` | Initial project plan (`PLAN_ANDROID_BRIDGE.md`) |
| `0f70f73` | Scaffold Android/Kotlin project structure |
| `d8fc232` | Add GitHub Actions CI workflow |
| `2b5f6d9` | Add `TelemetryEngine` + unit tests |
| `1c8a3f3` | Make project buildable + fix compile errors (build/deps/logic/tests) |
| `1714f8d` | Initialize `TelemetryEngine.latestFrame` |
| `28089db` | Resolve Kotlin compile errors found in CI |

## 3. Current state — CI is green ✅

GitHub Actions (`Kotlin compilation`, `Unit tests`, `Android lint`, `Debug APK build`) passes on `main`.
Latest green run: https://github.com/oneyc/odb2-android-bridge/actions/runs/48509957043

**Important:** green CI only means it compiles, lint passes, and unit tests pass. The app is a **skeleton** — there is no real Bluetooth, GPS, or HTTP implementation yet, so nothing runs end-to-end.

## 4. What exists

```
app/src/main/java/com/oneyc/obdbridge/
├── ObdBridgeApp.kt               # Application composition root (wires fakes today)
├── core/Clock.kt                 # Clock, SystemClock, FakeClock (shared, injectable)
├── obd/ObdDataSource.kt          # interface + Pid enum + PidReading + Frame
├── obd/Elm327Parser.kt           # parse `41 0C 1A F8` etc. (mode 01 PIDs)
├── obd/FakeObdDataSource.kt      # fake (random RPM/speed)
├── telemetry/TelemetryFrame.kt   # canonical frame model
├── telemetry/TelemetryEngine.kt  # fuse OBD + GPS -> TelemetryFrame
├── trip/TripState.kt             # sealed TripState + TripEvent(Type)
├── trip/TripManager.kt           # session lifecycle, 60s debounce, 30s min trip
├── gps/LocationProvider.kt       # interface + LocationReading
├── gps/FakeLocationProvider.kt   # fake GPS
├── upload/TelemetryUploader.kt   # interface + UploadResult + BatchUploadResult
├── upload/HttpTelemetryUploader.kt # OkHttp GET /api/upload (MVP) + status mapping
├── upload/UploadManager.kt       # retry + exponential backoff
├── upload/FrameDao.kt            # interface only (NO Room impl yet)
├── upload/FakeTelemetryUploader.kt
├── settings/AppSettings.kt       # EncryptedSharedPreferences (backend URL, token, eml, polling, GPS threshold)
├── settings/SettingsActivity.kt  # load/save form (launcher activity) + mock-drive entry
├── mockdrive/MockDriveActivity.kt # debug harness: fake OBD+GPS, live frame readout
├── recording/RecordingService.kt # foreground service stub (notification only)
└── di/Injection.kt               # manual DI holder (initialized by ObdBridgeApp)
app/src/test/java/com/oneyc/obdbridge/unit/
├── TelemetryEngineTest.kt
├── TripManagerTest.kt
├── HttpTelemetryUploaderTest.kt  # MockWebServer contract tests (200/401/429/500)
├── PipelineIntegrationTest.kt    # fake OBD+GPS -> engine -> uploader -> MockWebServer
├── PidParsingTest.kt             # ELM327 reply parsing (RPM/speed/coolant/throttle)
├── MockDriveActivityTest.kt      # Robolectric smoke test for Start/Stop harness
└── UploadManagerTest.kt
.github/workflows/ci.yml          # compile, unit tests, lint, assembleDebug
gradle/ + gradlew + gradlew.bat   # Gradle wrapper 8.7
```

**Implemented:** interfaces, fakes, `Elm327Parser` (mode 01 PIDs), `TelemetryEngine`, `TripManager`, `UploadManager` retry, `HttpTelemetryUploader` (GET MVP), single session owner (trip callbacks), per-PID freshness, cancellable polling, settings storage/UI, `Application` composition root, on-device mock-drive harness with live backend upload, foreground-service stub, CI.
**Not implemented:** real `ObdClient` Bluetooth SPP transport (parser exists, unused by a client), real Android `LocationProvider`, Room `@Entity/@Dao/@Database` + `UploadQueue`, real (hardware) service wiring, permissions flow, real Start/Stop recording UI.

## 5. Fixes already applied (from two review passes)

Build/infra:
- Added Gradle wrapper 8.7 + `gradle.properties`; applied `kotlin-kapt`.
- Removed manifest `package=` (AGP 8 uses `namespace`); fixed permissions (legacy BT ≤API 30, `POST_NOTIFICATIONS`), added cleartext for LAN backend, vector launcher icon.
- Added appcompat/material/constraintlayout/okhttp; removed nonexistent `androidx.bluetooth` and unresolved `obd-java` (JitPack kept configured).
- CI: removed the empty `--tests "*Integration*"` step, added `gradle/actions/setup-gradle`, `if-no-files-found: ignore`; cleaned `.gitignore`.

Compile errors (real, from CI logs):
- `TelemetryEngine.latestFrame` missing initializer.
- `FakeObdDataSource`: `coerceAtLeast(0)` → `0.0`; assignment-expression bodies → block bodies.
- `AppSettings`: `MasterKeys.AES256_GCM_SCHEME` → `AES256_GCM_SPEC`.

Logic:
- `TelemetryEngine`: injectable `Clock`, correct `Map<String,Any>` `valuesJson`, `startSession(id)`, GPS threshold injectable (50 m default), `throttleLast` fusion.
- `TripManager`: fixed mutable-property smart-casts (`when (val current = state)`), injectable clock, `Debouncing.startedAtUtcMs`, latch `MIN_TRIP_MET`, `TRIP_ENDED` on expiry.
- `UploadManager`: retry actually works now (failures are `UploadResult.Failure` values, so `retryWhen` was wrong).
- `AppSettings`/`SettingsActivity`: added `eml` and wired load/save.

## 6. Known issues / technical debt

### P0 — blocks a real runtime / first milestone
1. **No real-device path yet:** `Application` now initializes `Injection`, but with fakes; the mock-drive screen runs, yet there is no real `ObdClient`/`LocationProvider`, `RecordingService` is never started, and there is no real recording Start/Stop UI.
2. **`RecordingService` would crash on API 34:** `startForeground` with `connectedDevice|location` needs runtime `BLUETOOTH_CONNECT` + location permission (never requested); `POST_NOTIFICATIONS` not requested.
3. **`AppSettings` startup risk:** `EncryptedSharedPreferences.create`/`MasterKeys` can throw on keystore invalidation; unhandled in launcher `SettingsActivity`; `getInstance()` uses `!!`.
4. **Room not configured:** no `@Database/@Entity/@Dao`; `TelemetryFrame` has `UUID` + `Map<String,Any>` needing type converters.

### P1 — correctness / plan deviations
- `throttleLast` ≠ "one fused frame per cycle" (window misalignment/partial frames/lag); move to one batch/sample per cycle at the source with PID priority scheduling.
- `TripManager`/`TelemetryEngine` share one session id via `onSessionStarted`/`onSessionEnded` callbacks (the step-4 composition root must wire them, or the engine stays sessionless). `TripManager` starts a trip on first telemetry/reconnect now, but has no manual start/stop, doesn't gate short trips, isn't persisted (breaks `START_STICKY`), isn't thread-safe, and uses wall-clock durations.
- `UploadManager`: any *thrown* `IOException` is retried (typed results from `HttpTelemetryUploader` are not thrown, so an HTTP 401 is correctly not retried — covered by tests); `isRetryable` still falls back to substring matching on messages; batch bypasses manager retry; no jitter/cap; thrown-error path untested.
- **Plan/backend mismatch (verified against `torque-dash-next-master`):** backend dedups on `("sessionId", timestamp)` with `ON CONFLICT DO NOTHING`; it ignores `frameId` (lands in the `values` JSONB). Plan §6 assumes a unique `frameId`. Stable frame timestamps make retries idempotent, but two frames in the same millisecond in one session would collapse.
- Backend returns `403` for an unknown `eml` (not `401`); both are non-retryable in the uploader, so this is handled.
- Per-PID freshness defaults (RPM/speed 3 s, coolant/throttle 12 s) are static and assume the plan §4 cadence; derive them from `pollingIntervalMs` when the service is wired. `Frame.timestampMs` must share the engine's `Clock` (fakes are now clock-injectable), or fresh readings look future-dated.
- GPS rule inconsistency: plan §6 (`>100 m`) vs §14 (`<50 m` default); code accepts `<= 50`; settings threshold never passed to engine.
- Settings are inert (nothing consumes them).
- `endSession()` does not stop polling; the coordinator must call `stopPolling()` after `TRIP_ENDED` or the adapter/GPS keep running (frames are suppressed, so it is a battery/resource issue).
- `stopPolling()` cancels the engine-held subscription, then defers the source stop; single-subscriber by design (a second subscriber replaces the first).
- `FakeLocationProvider.startUpdates()` never updates `lastKnownLocation`.
- CI no longer has an integration-test step; no release build in CI.

### P2 / cleanup
- Unused deps: constraintlayout, lifecycle-runtime-ktx, coroutines, Room/kapt, Robolectric, kotlinx-coroutines-test, mockwebserver, uiautomator.
- `security-crypto:1.1.0-alpha06` old; `MasterKeys` deprecated.
- Fakes ship in release APK (in `src/main`) and `ObdBridgeApp` wires them unconditionally; move fakes to `src/debug` and gate on `BuildConfig.DEBUG` before any release build.
- Orphan `res/xml/data_extraction_rules.xml`; global `usesCleartextTraffic`; vector used as launcher icon instead of mipmap; README drift.

### Test-quality gaps
- Missing: thrown-4xx retry, `maxRetries=0`, and a controlled-`TestScheduler` test for `throttleLast` cadence.
- Never combine `throttleLast`/`sample` with `Schedulers.trampoline()` in tests — the sampler spins forever; use `TestScheduler` + `triggerActions()`.

## 7. Recommended next steps

> Steps 1–2 are implemented, and `PipelineIntegrationTest` covers the fake-OBD→engine→HTTP path. Remaining work starts at step 0 or 3.

| Order | Step | Hardware? |
|-------|------|-----------|
| 0 | **Verify backend:** TorqueDash-Next running, user registered (`eml`), `UPLOAD_API_TOKEN` set, manual `curl GET /api/upload` → `200 OK` | No |
| 1 | `HttpTelemetryUploader` (OkHttp) + MockWebServer contract tests (200/401/429/500; Bearer header; query encoding) | No |
| 2 | Cheap P1 fixes before wiring: single session owner (`TripManager` → `engine.startSession`), per-PID freshness, `stopPolling` cancellation | No |
| 3 | `ObdClient` Bluetooth SPP transport (ELM327 init + `Elm327Parser` already done; needs `ATZ/ATE0/ATL0/ATS0/ATSP0` and PID polling loop) | **Yes** |
| 4 | `Application` composition root + real `RecordingService` + permissions + Start/Stop → **first live RPM on dashboard** | Yes |
| 5 | Room `UploadQueue` (entity + converters + unique `frameId`), offline buffering, flush on reconnect, process-death recovery | No (later) |

## 8. Open question to resolve first
Is the TorqueDash-Next backend already deployed with a registered `eml` and `UPLOAD_API_TOKEN`, and has a manual `curl` upload returned `200 OK`?
- **Yes** → start at step 1 (uploader + contract tests).
- **No** → step 0 (backend + curl verification) is the real next action.

## 9. Useful commands

```bash
./gradlew compileDebugKotlin     # compile
./gradlew testDebugUnitTest      # unit tests
./gradlew lintDebug              # lint
./gradlew assembleDebug          # debug APK
```

CI runs all of the above on push/PR to `main`. Physical Bluetooth + vehicle tests are manual (plan Level 4/5).
