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
├── obd/Elm327Transport.kt        # byte-link abstraction (fakeable)
├── obd/BluetoothSppTransport.kt  # Bluetooth Classic SPP/RFCOMM transport
├── obd/Elm327ObdClient.kt        # ObdDataSource over a transport (init + priority polling)
├── obd/FakeObdDataSource.kt      # fake (random RPM/speed)
├── telemetry/TelemetryFrame.kt   # canonical frame model
├── telemetry/TelemetryEngine.kt  # fuse OBD + GPS -> TelemetryFrame
├── trip/TripState.kt             # sealed TripState + TripEvent(Type)
├── trip/TripManager.kt           # session lifecycle, 60s debounce, 30s min trip
├── gps/LocationProvider.kt       # interface + LocationReading
├── gps/AndroidLocationProvider.kt # real GPS (LocationManager, permission-aware)
├── gps/FakeLocationProvider.kt   # fake GPS
├── upload/TelemetryUploader.kt   # interface + UploadResult + BatchUploadResult
├── upload/HttpTelemetryUploader.kt # OkHttp GET /api/upload (MVP) + status mapping
├── upload/UploadManager.kt       # retry + exponential backoff
├── upload/FrameDao.kt            # persistence interface
├── upload/RoomFrameDao.kt        # Room-backed implementation (entity <-> frame)
├── upload/QueueFlusher.kt        # drain offline queue, delete only accepted frames
├── upload/FrameArchiver.kt       # upload now, or queue on failure
├── upload/db/                    # PendingFrameEntity, DAO, database, values JSON bridge
├── upload/FakeTelemetryUploader.kt
├── settings/AppSettings.kt       # EncryptedSharedPreferences (backend URL, token, eml, polling, GPS threshold)
├── settings/SettingsActivity.kt  # settings + Start/Stop recording + permissions + mock entry
├── mockdrive/MockDriveActivity.kt # debug harness: fake OBD+GPS, live frame readout
├── recording/RecordingService.kt # real foreground service: OBD + GPS + upload/queue
└── di/Injection.kt               # manual DI holder (initialized by ObdBridgeApp)
app/src/test/java/com/oneyc/obdbridge/unit/
├── TelemetryEngineTest.kt
├── TripManagerTest.kt
├── HttpTelemetryUploaderTest.kt  # MockWebServer contract tests (200/401/429/500)
├── PipelineIntegrationTest.kt    # fake OBD+GPS -> engine -> uploader -> MockWebServer
├── PidParsingTest.kt             # ELM327 reply parsing (RPM/speed/coolant/throttle)
├── Elm327ObdClientTest.kt        # init sequence + priority polling with a fake transport
├── RoomFrameDaoTest.kt           # Robolectric in-memory Room: dedup, order, retention
├── QueueFlusherTest.kt           # drain/retain behaviour with a fake uploader
├── FrameArchiverTest.kt          # upload-or-queue policy
├── MockDriveActivityTest.kt      # Robolectric smoke test for Start/Stop harness
└── UploadManagerTest.kt
.github/workflows/ci.yml          # compile, unit tests, lint, assembleDebug
gradle/ + gradlew + gradlew.bat   # Gradle wrapper 8.7
```

**Implemented:** interfaces, fakes, `Elm327Parser` + `Elm327ObdClient` + `BluetoothSppTransport`, `TelemetryEngine`, `TripManager`, `UploadManager` retry, `HttpTelemetryUploader` (GET MVP), Room offline queue + `QueueFlusher` + `FrameArchiver`, real `AndroidLocationProvider`, `Application` composition root (real adapter when a MAC is set, else fake), real `RecordingService` (OBD + GPS + upload-or-queue + periodic flush), permission flow + Start/Stop in Settings, mock-drive harness, CI.
**Not implemented:** verified only on the emulator with fakes — real dongle/GPS run pending; trip/queue state not persisted across process death (`START_STICKY` restarts empty); no release build in CI.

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
1. **Real hardware not yet exercised:** composition root + `RecordingService` are real, but verified only on the emulator with fakes. Set the OBD MAC in Settings and run against the vLinker to validate `BluetoothSppTransport`.
2. **Foreground service must be started from the UI:** Android 14 rejects a location-type FGS started from the background (verified: `am start-foreground-service` fails, Settings Start works). Keep the permission-then-start flow.
3. **`AppSettings` startup risk:** `EncryptedSharedPreferences.create`/`MasterKeys` can throw on keystore invalidation; unhandled in launcher `SettingsActivity`; `getInstance()` uses `!!`.
4. **No process-death resume:** `START_STICKY` restarts the service but the trip session is not persisted; queued frames survive in Room, in-flight trip identity does not.

### P1 — correctness / plan deviations
- `throttleLast` ≠ "one fused frame per cycle" (window misalignment/partial frames/lag); move to one batch/sample per cycle at the source with PID priority scheduling.
- `TripManager`/`TelemetryEngine` share one session id via `onSessionStarted`/`onSessionEnded` callbacks (the step-4 composition root must wire them, or the engine stays sessionless). `TripManager` starts a trip on first telemetry/reconnect now, but has no manual start/stop, doesn't gate short trips, isn't persisted (breaks `START_STICKY`), isn't thread-safe, and uses wall-clock durations.
- `UploadManager`: any *thrown* `IOException` is retried (typed results from `HttpTelemetryUploader` are not thrown, so an HTTP 401 is correctly not retried — covered by tests); `isRetryable` still falls back to substring matching on messages; batch bypasses manager retry; no jitter/cap; thrown-error path untested.
- **Plan/backend mismatch (verified against `torque-dash-next-master`):** backend dedups on `("sessionId", timestamp)` with `ON CONFLICT DO NOTHING`; it ignores `frameId` (lands in the `values` JSONB). Plan §6 assumes a unique `frameId`. Stable frame timestamps make retries idempotent, but two frames in the same millisecond in one session would collapse.
- Backend returns `403` for an unknown `eml` (not `401`); both are non-retryable in the uploader, so this is handled.
- Per-PID freshness defaults (RPM/speed 3 s, coolant/throttle 12 s) are static and assume the plan §4 cadence; derive them from `pollingIntervalMs` when the service is wired. `Frame.timestampMs` must share the engine's `Clock` (fakes are now clock-injectable), or fresh readings look future-dated.
- `RecordingService` never calls `TripManager.checkDebounceExpired()`, so a link loss leaves the trip in Debouncing instead of ending after 60 s (service-level trip tick missing).
- GPS rule inconsistency: plan §6 (`>100 m`) vs §14 (`<50 m` default); code accepts `<= 50`.
- `endSession()` does not stop polling; the coordinator must call `stopPolling()` after `TRIP_ENDED` or the adapter/GPS keep running (frames are suppressed, so it is a battery/resource issue).
- `stopPolling()` cancels the engine-held subscription, then defers the source stop; single-subscriber by design (a second subscriber replaces the first).
- `FakeLocationProvider.startUpdates()` never updates `lastKnownLocation`.
- `QueueFlusher` uses `runBlocking` around suspend DAO calls inside an Rx `Single`; acceptable for a background flush but a coroutine-native API would be cleaner. It is not yet invoked by the service.
- `BluetoothSppTransport` reads with `available()` + sleep (no reliable socket timeout); verify against the real adapter, and handle `ATZ` boot delay if the first reply is slow.
- CI no longer has an integration-test step; no release build in CI.

### P2 / cleanup
- Unused deps: constraintlayout, lifecycle-runtime-ktx, kotlinx-coroutines-test, uiautomator.
- `security-crypto:1.1.0-alpha06` old; `MasterKeys` deprecated.
- Fakes ship in release APK (in `src/main`) and `ObdBridgeApp` wires them unconditionally; move fakes to `src/debug` and gate on `BuildConfig.DEBUG` before any release build.
- Orphan `res/xml/data_extraction_rules.xml`; global `usesCleartextTraffic`; vector used as launcher icon instead of mipmap; README drift.

### Test-quality gaps
- Missing: thrown-4xx retry, `maxRetries=0`, and a controlled-`TestScheduler` test for `throttleLast` cadence.
- Never combine `throttleLast`/`sample` with `Schedulers.trampoline()` in tests — the sampler spins forever; use `TestScheduler` + `triggerActions()`.

## 7. Recommended next steps

> Steps 0–5 are implemented. `RecordingService` was verified on the emulator (foreground types, live notification, uploads with an empty offline queue). Remaining work is hardware validation and process-death resume.

| Order | Step | Hardware? |
|-------|------|-----------|
| 0 | **Verify backend:** ✅ done against `torque.tyroneong.com` (`200 OK`) | No |
| 1 | `HttpTelemetryUploader` (OkHttp) + MockWebServer contract tests | ✅ done |
| 2 | Single session owner, per-PID freshness, `stopPolling` cancellation | ✅ done |
| 3 | `Elm327Parser` + `Elm327ObdClient` + `BluetoothSppTransport` (fake-transport tests) | ✅ code done; **verify on dongle** |
| 4 | `Application` composition root + real `RecordingService` + permissions + Start/Stop | ✅ code done; verified on emulator |
| 5 | Room queue (`PendingFrameEntity`/DAO/`RoomFrameDao`) + `QueueFlusher` + `FrameArchiver` | ✅ done |
| 6 | **Hardware validation:** set OBD MAC, pair vLinker, run against vehicle → first live RPM | **Yes** |
| 7 | Process-death resume: persist trip/session, reattach to queue on `START_STICKY` | No |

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
