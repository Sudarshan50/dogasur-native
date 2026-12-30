# Dogasur — native apps

Companion app for YC e-bike locks: scan → unlock → hold the ride → lock, with
telemetry (speed, battery, range) surfaced in-app and on system surfaces.

| | |
|---|---|
| `ios/` | Swift + SwiftUI + CoreBluetooth + ActivityKit (Live Activity / Dynamic Island). Lock-driven background keep-alive via `bluetooth-central` state restoration. |
| `android/` | Kotlin + Jetpack Compose + BluetoothGatt. A `connectedDevice` foreground service owns the GATT link, keep-alive scheduler, and reconnect. |

Both apps share one architecture (single ride engine, one outstanding command,
durable rider intent with STOP precedence, per-field telemetry freshness) and one
design language (the signature dial: listening sweep → open-rim battery gauge).

## Build

Secrets are **not** in this repo — they're injected per environment:

- **iOS**: copy `ios/Dogasur/Config/Secrets.example.swift` → `Secrets.swift`, fill
  in values, then build the `Dogasur` scheme (iOS 16.2+).
- **Android**: copy `android/local.properties.example` → `android/local.properties`,
  fill in values, then `./gradlew :app:assembleDebug`.

## CI

GitHub Actions builds both apps on push (see `.github/workflows/`):

- **Android** (`android.yml`): unit tests + debug APK artifact on `ubuntu-latest`.
- **iOS** (`ios.yml`): unsigned simulator build of app + widget on `macos-15`.

Required repository secrets (Settings → Secrets and variables → Actions):

| Secret | Used for |
|---|---|
| `AUTH_API_URL` | Dogasur auth/rides backend base URL |
| `LOG_SHARE_PASSWORD` | Support gate before log export |
| `YC_DEFAULT_KEY_HEX` | Provisioned YC session key (32 hex chars) |
| `YUMA_SDK_KEY_HEX` | Provisioned alternate-stack key (32 hex chars) |
| `YUMA_SDK_NONCE_HEX` | Provisioned alternate-stack nonce (32 hex chars) |
