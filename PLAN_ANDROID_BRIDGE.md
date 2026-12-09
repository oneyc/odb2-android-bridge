# TorqueDash-Next + Android OBD Bridge — Revised Project Plan

**Goal:** Plug a vLinker MC+ OBD-II dongle into a car, read live PIDs on an Android device, and stream telemetry to a self-hosted TorqueDash-Next dashboard — no Torque Pro app required.

**First milestone:** Read actual RPM from vLinker MC+ → send it to TorqueDash-Next → see it on the dashboard.

---

## 1. Architecture

```
Car OBD-II port
        │ Bluetooth Classic (SPP)
        ▼
vLinker MC+ dongle
        │ RFCOMM / Bluetooth
        ▼
Android device (phone or head unit)
  ┌──────────────────────────────────────────────┐
  │  RecordingService (foreground)               │  ← lifecycle, process-death survival
  │  ObdClient                                   │  ← Bluetooth, ELM327, PID polling
  │  TelemetryEngine                             │  ← normalization, timestamps, GPS fusion
  │  TripManager                                 │  ← session lifecycle, debounce, state machine
  │  UploadQueue (Room/SQLite)                   │  ← pending frames, deduplication
  │  UploadManager                               │  ← HTTP batching, retries
  │  Settings                                    │  ← backend URL, token, polling config
  └──────────────────────────────────────────────┘
        │ HTTPS / HTTP (GET /api/upload MVP; POST batch v2)
        ▼
TorqueDash-Next backend (Docker Compose)
  └─ Express + TimescaleDB
        │ /api/upload?eml=...&session=...&frameId=...
        │ Authorization: Bearer <UPLOAD_API_TOKEN>
        ▼
React dashboard (localhost:8080)
  └─ gauges, overlay chart, GPS map, replay, CSV/PDF, AI analysis
```

---

## 2. Component Design & Kotlin Interfaces

### 2.1 Core Interfaces

```kotlin
// Hardware abstraction — testable without physical dongle
interface ObdDataSource {
    fun connect(): Completable
    fun disconnect(): Completable
    fun isConnected(): Boolean
    fun pollPid(pid: Pid): Single<PidReading>
    fun startPolling(intervalMs: Long): Flowable<Frame>
    fun stopPolling(): Completable
}

enum class Pid(val mode: Int, val pid: Int) {
    RPM(0x01, 0x0C),
    SPEED(0x01, 0x0D),
    COOLANT_TEMP(0x01, 0x05),
    THROTTLE_POS(0x01, 0x11)
}

data class PidReading(
    val pid: Pid,
    val value: Double,
    val rawResponse: String,
    val timestampMs: Long
)

data class TelemetryFrame(
    val frameId: UUID,              // unique per frame for dedup
    val sessionId: UUID,            // stable session grouping
    val timestampUtcMs: Long,       // UTC, not local
    val rpm: Double?,
    val speedKph: Double?,
    val coolantTempC: Double?,
    val latitude: Double?,          // from phone GPS, independent source
    val longitude: Double?,
    val gpsAccuracyM: Float?,
    val gpsTimestampUtcMs: Long?,
    val valuesJson: Map<String, Any> // raw OBD payload bag
)
```

```kotlin
// GPS abstraction — independent of OBD polling
interface LocationProvider {
    fun startUpdates(): Flowable<LocationReading>
    fun stopUpdates(): Completable
    val lastKnownLocation: LocationReading?
}

data class LocationReading(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float,
    val timestampUtcMs: Long
)
```

```kotlin
// Upload abstraction — testable with FakeTelemetryUploader
interface TelemetryUploader {
    fun uploadFrame(frame: TelemetryFrame): Single<UploadResult>
    fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult>
}

sealed class UploadResult {
    object Success : UploadResult()
    data class Failure(val throwable: Throwable, val retryable: Boolean) : UploadResult()
}

data class BatchUploadResult(
    val uploaded: Int,
    val failed: Int,
    val failedFrames: List<TelemetryFrame>
)
```

```kotlin
// Persistence abstraction — Room/SQLite
interface FrameDao {
    suspend fun insertFrame(frame: TelemetryFrame): Long
    suspend fun getPendingFrames(limit: Int): List<TelemetryFrame>
    suspend fun markUploaded(frameIds: List<UUID>): Int
    suspend fun deleteUploadedOlderThan(days: Int): Int
    suspend fun countPending(): Int
}
```

```kotlin
// Trip state machine
sealed class TripState {
    object Idle : TripState()
    data class Active(val sessionId: UUID, val startedAtUtcMs: Long) : TripState()
    data class Debouncing(val sessionId: UUID, val disconnectAtUtcMs: Long) : TripState()
}

data class TripEvent(
    val type: TripEventType,
    val timestampUtcMs: Long,
    val sessionId: UUID?
)

enum class TripEventType { CONNECTED, TELEMETRY_RECEIVED, DISCONNECTED, RECONNECTED, MIN_TRIP_MET }
```

### 2.2 Component Responsibilities

| Component | Responsibility | Depends On |
|-----------|---------------|------------|
| `ObdClient` | Bluetooth SPP connection, ELM327 init, raw PID polling | `ObdDataSource` impl |
| `TelemetryEngine` | Normalize readings into `TelemetryFrame`, assign `frameId` + `timestampUtcMs`, fuse GPS | `ObdDataSource`, `LocationProvider`, fake clock |
| `TripManager` | Start/end sessions, 60s debounce, 30s min trip, state transitions | `TelemetryEngine`, fake clock for tests |
| `UploadQueue` | Room/SQLite persistence of pending frames, dedup by `frameId` | `FrameDao` |
| `UploadManager` | HTTP uploads (GET MVP / POST batch v2), batching, retries, backoff | `TelemetryUploader`, `UploadQueue` |
| `RecordingService` | Foreground service (`connectedDevice` + `location` types), binds all components, survives process death | All above |

---

## 3. OBD Library Evaluation

| Library | Status | vLinker MC+ SPP | Verdict |
|---------|--------|-----------------|---------|
| `obd-java` | Mature, stable, widely used | Bluetooth SPP supported | **Recommended for MVP** |
| `obd-java-api` | Older, less maintained | Unknown SPP support | Avoid unless `obd-java` fails |
| Custom ELM327 AT parser | Full control, high effort | Direct control | Fallback if libraries fail |

**Recommendation:** Start with `obd-java`. If it doesn't work with vLinker MC+ SPP, write a minimal ELM327 AT command wrapper (`ATZ`, `ATE0`, `ATSP0`, `010C`, etc.) rather than depending on an abandoned library.

---

## 4. Polling Strategy

- **Default:** 2 Hz polling cycle.
- **PID priorities:** RPM and speed polled every cycle (2 Hz); coolant temp and throttle every 5–10 cycles (0.2–0.4 Hz).
- **5 Hz:** Experimental, not in initial release.
- **10 Hz:** Removed from initial release.
- **GPS:** Independent 1 Hz sampling from `LocationProvider`, fused into frames by `TelemetryEngine`.

---

## 5. Backend Integration

### 5.1 MVP (GET endpoint)
Retain existing `GET /api/upload`. Android sends one frame per request:
```
GET /api/upload
  ?eml=...&session=...&frameId=...&time=...&kc=...&kd=...&kff1005=...&kff1006=...
Authorization: Bearer <UPLOAD_API_TOKEN>
```

### 5.2 V2 (POST batch JSON) — recommended after MVP
Add a batch endpoint to reduce HTTP overhead and improve reliability:
```
POST /api/upload/batch
Content-Type: application/json
Authorization: Bearer <UPLOAD_API_TOKEN>

{
  "eml": "user@example.com",
  "session": "uuid-session-id",
  "frames": [
    {"frameId": "...", "timeUtcMs": ..., "kc": 980, "kd": 42, "kff1005": -0.123, "kff1006": 51.5, "values": {...}}
  ]
}
```

Backend dedup: store `frameId` (UUID) with a unique constraint; ignore exact duplicates on re-upload after process death.

---

## 6. Data Integrity

- **Unique frame ID:** UUID per `TelemetryFrame`, generated at creation time.
- **UTC timestamps:** All timestamps stored/transmitted in UTC. No local time.
- **Stable session ID:** UUID generated at trip start, immutable for the trip's lifetime.
- **Deduplication:** Backend unique constraint on `frameId` (or equivalent). Client marks frames uploaded only after `200 OK`.
- **Missing coordinates:** `latitude`/`longitude` nullable. A frame without GPS is still valid.
- **Stale GPS rejection:** `TelemetryEngine` rejects GPS readings older than 30s or with accuracy > 100m.

---

## 7. Android Foreground Service

- **Service type:** `connectedDevice` (for Bluetooth communication) + `location` (for continuous GPS).
- **Notification:** Persistent, e.g. "Recording OBD trip — RPM: 980".
- **Process death:** `RecordingService` is `START_STICKY`; `TripManager` and `UploadQueue` persist state to Room/SharedPreferences so trips resume after restart.
- **Battery optimization:** Prompt user to whitelist app.

---

## 8. Testing Strategy (Five Levels)

### Level 1 — Unit Tests (JUnit + MockK)
- `TelemetryEngineTest`: frame normalization, GPS fusion, stale GPS rejection
- `TripManagerTest`: start → active → debounce → end transitions with fake clock
- `UploadManagerTest`: retry logic, backoff, batch splitting
- `PidParsingTest`: ELM327 response parsing

### Level 2 — Integration Tests (JUnit + MockK)
- `ObdClient` + `FakeObdDataSource`: full poll → frame pipeline
- `TripManager` + `UploadQueue`: session persistence across simulated restarts
- `RecordingService` binding: components start/stop correctly

### Level 3 — API Contract Tests (MockWebServer)
- Mock backend returns `200 OK`, `401`, `429`, `500`
- Verify `Authorization: Bearer` header present
- Verify GET param encoding
- Verify batch POST (v2) payload shape
- Verify retry on `500`, no retry on `401`

### Level 4 — Hardware Tests (vLinker MC+ + Android device)
- Pair and connect via Bluetooth SPP
- Read RPM, speed, coolant
- Continuous polling for 10 minutes without disconnect

### Level 5 — End-to-End (vehicle + phone + backend)
- Stationary engine test (idle)
- City + highway driving
- Multiple ignition cycles (trip start/stop)
- Network outage simulation (offline buffering → recovery)
- 2–3 hour stress test

---

## 9. Test Fakes (Build Early)

| Fake | Purpose |
|------|---------|
| `FakeObdDataSource` | Simulates vehicle readings without hardware |
| `FakeTelemetryUploader` | Simulates backend responses (success/error/retry) |
| `FakeLocationProvider` | Simulates GPS with controllable accuracy/timestamp |
| `FakeClock` | Deterministic time for trip lifecycle tests |
| `MockWebServer` | Real HTTP contract testing for upload endpoint |

### Deterministic Vehicle Scenarios
1. **Engine start:** Connect → RPM 0 → RPM 800 (idle) → trip starts
2. **Idling:** RPM stable 800, speed 0 for 2 minutes → trip stays active
3. **Acceleration:** RPM climbs 800 → 3000, speed 0 → 60 kph
4. **Cruising:** Stable speed 100 kph, RPM 2500
5. **Disconnection:** Bluetooth drops → debounce 60s → trip ends
6. **Reconnection:** Bluetooth returns within 60s → same session continues
7. **Engine shutdown:** RPM drops to 0, disconnect → trip ends after debounce

---

## 10. Development Milestones & Acceptance Criteria

### Phase 1 — Basic Functionality (Week 1)
- [ ] Backend deployed via Docker Compose, user registered, `UPLOAD_API_TOKEN` set
- [ ] Manual `curl` upload to `GET /api/upload` returns `200 OK`
- [ ] Android app pairs with vLinker MC+, establishes RFCOMM connection
- [ ] Reads RPM, speed, coolant from OBD
- [ ] Continuous polling runs for 10 minutes without disconnect
- [ ] **First E2E milestone:** Real RPM from vLinker MC+ → TorqueDash-Next → visible on dashboard

### Phase 2 — Integration (Week 2)
- [ ] Multiple PID polling with priority scheduling (RPM/speed frequent, coolant infrequent)
- [ ] `TelemetryEngine` normalizes frames with `frameId`, UTC timestamps, GPS fusion
- [ ] `TripManager` creates sessions on valid telemetry
- [ ] GPS integrated from phone location provider
- [ ] Dashboard replay shows uploaded session with gauges and map
- [ ] Manual trip start/stop acceptable initially

### Phase 3 — Reliability (Week 3)
- [ ] Bluetooth reconnection after dropout
- [ ] Ignition cycling with 60s trip debounce
- [ ] Offline buffering: frames queued in Room when no network
- [ ] Recovery: pending frames uploaded on reconnection
- [ ] Partial upload failure handling (batch split, retry failed frames)
- [ ] Android process death recovery (trip state + pending frames survive)
- [ ] Screen-off recording (foreground service active)
- [ ] Adapter communication timeouts handled

### Phase 4 — Real-World Validation (Week 4)
- [ ] Stationary engine test (idle)
- [ ] City + highway driving
- [ ] Multiple ignition cycles (trip fragmentation check)
- [ ] Network outage simulation (airplane mode → buffer → flush)
- [ ] Extended screen-off recording (30+ min)
- [ ] 2–3 hour stress test

### Phase 5 — Stabilization (Week 5)
- [ ] Metrics measured: missing frames, duplicate records, polling frequency, GPS accuracy, upload latency, battery consumption, session fragmentation
- [ ] Bug fixes from real-world testing
- [ ] Settings UI polished (backend URL, token, polling rate, GPS accuracy threshold)
- [ ] Release candidate

---

## 11. CI/CD (GitHub Actions)

Every pull request runs:
- Kotlin compilation (`./gradlew compileDebugKotlin`)
- Unit tests (`./gradlew testDebugUnitTest`)
- Integration tests (`./gradlew testDebugUnitTest --tests "*Integration*"`)
- Android lint (`./gradlew lintDebug`)
- Debug APK build (`./gradlew assembleDebug`)

Physical Bluetooth and vehicle tests remain manual.

---

## 12. Revised Five-Week MVP Progression

| Week | Focus | Deliverable |
|------|-------|-------------|
| 1 | Backend validation + Android skeleton + Bluetooth connection + initial OBD readings | Real RPM on dashboard |
| 2 | Multiple PID polling + telemetry normalization + backend integration | Multi-PID sessions visible |
| 3 | TripManager + SQLite queue + upload reliability | Offline buffering, retries, debounce |
| 4 | Foreground service + GPS + reconnection + settings | Background recording, process-death survival |
| 5 | Real-world testing + debugging + stabilization | Stress-tested MVP |

---

## 13. Dependencies (Android)

```kotlin
// Core
androidx.core:core-ktx
androidx.lifecycle:lifecycle-runtime-ktx
androidx.room:room-runtime, room-ktx
androidx.security:security-crypto // EncryptedSharedPreferences for token

// Reactive
kotlinx.coroutines
kotlinx.coroutines.android
rxkotlin / rxjava3 (if obd-java uses RxJava)

// Bluetooth & Location
androidx.bluetooth (if targeting Android 12+)
ACCESS_FINE_LOCATION, BLUETOOTH_CONNECT, BLUETOOTH_SCAN

// Testing
junit, mockk, mockwebserver, robolectric (optional)
```

---

## 14. Open Questions — RESOLVED

| Question | Decision |
|----------|----------|
| vLinker MC+ variant | **Bluetooth Classic (SPP)** — confirmed |
| Backend upload method | **GET for MVP** — no `POST /api/upload/batch` for now |
| GPS accuracy threshold | **< 50m** default, tunable in Settings |

## 15. Repo Forking & Setup (Do This First)

You downloaded this repo as a ZIP (not forked, not cloned with git history). Before starting development, fork it online and re-clone so you have your own remote to push to:

### 1. Fork on GitHub
1. Go to https://github.com/moesix/torque-dash-next
2. Click **Fork** → create it under your own GitHub account
3. This gives you `https://github.com/<your-username>/torque-dash-next.git`

### 2. Re-clone your fork locally
```bash
# Remove the downloaded folder (or keep it as backup)
cd /Users/wan-yc/Documents
rm -rf torque-dash-next-master

# Clone YOUR fork
git clone https://github.com/<your-username>/torque-dash-next.git
cd torque-dash-next

# Add the original as upstream (optional, for pulling future updates)
git remote add upstream https://github.com/moesix/torque-dash-next.git
```

### 3. Where the Android app lives
The Android bridge app is a **separate Kotlin project** — it does **not** go inside this repo. Create it side-by-side:

```bash
cd /Users/wan-yc/Documents
git clone https://github.com/<your-username>/torque-dash-android.git  # create this repo on GitHub first
# or: mkdir torque-dash-android && cd torque-dash-android && git init
```

```
Documents/
├── torque-dash-next/        # Forked backend + dashboard (this repo)
└── torque-dash-android/     # New Android bridge app (separate repo)
```

### 4. Backend prerequisites (Week 1)
- Deploy TorqueDash-Next via Docker Compose (per `README.md` / `docs/deployment.md`)
- Register a user account — this email is your `eml` param
- Set `UPLOAD_API_TOKEN` in `.env` (`openssl rand -hex 24`)
- Verify manual `curl` upload returns `200 OK`

---

<footer>
Revised: Wed Dec 09 2026. Incorporates feedback on architecture, reliability, testability, and incremental delivery.

Repo split: torque-dash-next (backend, forked) + torque-dash-android (new, separate).
</footer>
```
