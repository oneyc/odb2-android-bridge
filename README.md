# OBD Android Bridge

Android bridge app that reads live OBD-II PIDs from a vLinker MC+ dongle (Bluetooth Classic SPP)
and streams telemetry to a self-hosted TorqueDash-Next dashboard.

Part of the **TorqueDash-Next** project — see [PLAN_ANDROID_BRIDGE.md](./PLAN_ANDROID_BRIDGE.md).

## Architecture

```
Car OBD-II port → vLinker MC+ (Bluetooth Classic SPP) → Android device → TorqueDash-Next backend
```

| Component | Responsibility |
|-----------|---------------|
| `ObdClient` / `ObdDataSource` | Bluetooth SPP, ELM327 init, PID polling |
| `TelemetryEngine` | Normalize readings into `TelemetryFrame`, UTC timestamps, GPS fusion |
| `TripManager` | Session lifecycle, 60s debounce, 30s min trip |
| `UploadQueue` (Room/SQLite) | Pending frames, dedup by `frameId` |
| `UploadManager` | HTTP uploads, batching, retries, backoff |
| `RecordingService` | Foreground service, survives process death |

## Packages

- `com.oneyc.obdbridge.obd` — OBD data source, PIDs, readings
- `com.oneyc.obdbridge.telemetry` — `TelemetryFrame` data class
- `com.oneyc.obdbridge.upload` — `TelemetryUploader`, `FrameDao`, `UploadManager`
- `com.oneyc.obdbridge.trip` — `TripManager`, `TripState`
- `com.oneyc.obdbridge.gps` — `LocationProvider`
- `com.oneyc.obdbridge.settings` — `AppSettings` (EncryptedSharedPreferences)
- `com.oneyc.obdbridge.recording` — `RecordingService`
- `com.oneyc.obdbridge.settings` — `SettingsActivity`
- `com.oneyc.obdbridge.di` — Manual DI + `FakeClock`

## Fakes (for testing without hardware)

- `FakeObdDataSource` — simulated RPM/speed/coolant/throttle
- `FakeTelemetryUploader` — configurable success/error/retry
- `FakeLocationProvider` — controllable GPS
- `FakeClock` — deterministic time

## Getting Started

1. Clone: `git clone https://github.com/oneyc/odb2-android-bridge.git`
2. Open in Android Studio (Hedgehog or later)
3. Sync Gradle and run on a device/emulator (API 24+)
4. Configure backend URL + token in Settings
5. Pair vLinker MC+ via Bluetooth Classic SPP

## Testing

```bash
./gradlew testDebugUnitUnitTest        # Unit tests
./gradlew testDebugUnitTest --tests "*Integration*"  # Integration tests
./gradlew lintDebug                    # Android lint
./gradlew assembleDebug                # Debug APK
```

Physical Bluetooth and vehicle tests remain manual (see Phase 4 in PLAN_ANDROID_BRIDGE.md).

## License

MIT
