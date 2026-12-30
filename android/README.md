# Dogasur — native Android port

Pure native Android (Kotlin + Jetpack Compose + BluetoothGatt) port of the
Dogasur React Native app: a companion app for YC BLE e-bike
locks. Same flows, same protocol, same design language.

## Stack

- Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, minSdk 26, target/compileSdk 34
- Jetpack Compose (BOM 2024.12.01, foundation only — the design system is custom)
- `BluetoothGatt` + `BluetoothLeScanner`, coroutines + StateFlow
- OkHttp + org.json (Dogasur auth/rides API), EncryptedSharedPreferences (token)
- No Hilt: a manual composition root (`di/AppContainer`) mirrors the RN `di/container.ts`

## Architecture

```
domain/           models + interfaces (Logger, BleRadio, BleLink, AuthGateway, RideGateway)
data/
  crypto/         AES block/CCM/CTR/CBC (javax.crypto) — port of aesCcm/aesCbc/aesBlock
  protocol/       YC v2: Yc constants + nonce, CRC-16/CCITT-FALSE, YcSession (framing +
                  session-key TLV), telemetry TLV parsing (exact scales)
  ble/            GattClient (BleRadio): scanning + connection factory;
                  GattConnection (BleLink): one serialized GATT link per owner
  auth/ rides/    OkHttp API client, gateways, EncryptedSharedPreferences token store
infrastructure/logging/  LogBus (pub/sub + logcat) + FileLogStore (filesDir log, FileProvider share)
services/
  RideEngine      ONE serialized coroutine event consumer owns every transition
                  (idle → scanning → connecting → discovering → handshaking → commanded
                  → held → reconnecting → stopping → closed)
  RideLink        per-epoch link: arm-before-write, ATT vs application-reply deadlines,
                  (rideID, intentRevision, linkEpoch, operationID) stamps, stream poisoning
  IntentJournal   durable rider intent (STARTING/HOLDING/STOPPING + revision + possible
                  actuation) — survives process death, pending STOP has precedence on relaunch
  ObservationBuffer  per-field samples (rideID, linkEpoch, receiveSeq, UTC+monotonic);
                  a missing field never refreshes the previous value; stale = dash, never 0
  ReportOutbox    durable per-ride ordered events with stable event IDs (server dedup)
  HoldScheduler   elapsedRealtime, ONE next deadline, reconcile once on late wake — no bursts
  RideService     connectedDevice FGS; owns the engine; applies the background contract
  RideNotification ongoing ride surface: chronometer, ride-scoped immutable STOP intent
di/               AppContainer (composition root)
ui/               theme tokens + motion contract, signature dial (one rim, two jobs),
                  screens (Auth / Nearby / Ride / Account drawer), ViewModel + controllers
```

Load-bearing invariants (the architect's decisions):

1. Intent / observation / reporting are three separate facts; none substitutes
   for another. A durable `stopping` intent survives process death without
   claiming the lock engaged.
2. One engine, one outstanding application command per link, one durable intent.
   UI / notification / reporting never acquire their own GATT connection.
3. Expected reply armed BEFORE the write; ATT completion and application reply
   have separate deadlines; stale-epoch callbacks ignored; an expired ambiguous
   command poisons the stream → clean session boundary + status query first.
4. STOP precedence: fence latch + higher intent revision commit BEFORE any
   mutating write; possible-actuation journaled before dispatch; queued
   start/renewal/repair cancelled; intent rechecked before every physical write;
   duplicate STOPs join one operation.
5. FGS does not keep the CPU awake. The scheduler reconciles once on late wake.
6. Recover-on-drift: only for the same authorized unexpired holding ride,
   current-epoch evidence, no stop fence; status → CI1 if off → verify on →
   CW0 if locked → verify unlocked+on; bounded; repeated drift is actionable.
7. Telemetry carries freshness; 7.5s without a fresh report removes Live and
   turns readings to dashes. Never infer lock state from absence of connection.

## YC v2 protocol (reimplemented from the binary)

- Nonce: 13 bytes from the peripheral MAC: `mac ‖ mac ‖ 0x00`.
- Session key: provisioned at build time (`YC_DEFAULT_KEY_HEX`);
  the get-session-key response overwrites its last 4 bytes (TLV 0x80).
- Framing: `"YA" + AES-CCM(msgLen + payload + CRC16) + "ED"`, AES-CCM
  (13-byte nonce, 4-byte tag, AAD `"yulu_connect"`).
- Responses: `"YB" + AES-CTR ciphertext + "ED"` (no CCM tag on responses).
- Handshake `"sSK"` → apply TLV 0x80; unlock `"CW0"` → expect `"OK"`/`"IS"`;
  lock `"CI0"`; power-on `"CI1"`; status `"IGS"` (TLV scales in `data/protocol/Telemetry.kt`).
- GATT: Nordic UART service `6e400001-…`, write `6e400002-…`, notify `6e400003-…`, MTU 247.

## Build

Prereqs: JDK 17, Android SDK 34, and either Android Studio or a local `gradle`
(only needed once to generate the wrapper JAR — the wrapper scripts and
`gradle-wrapper.properties` are committed, the binary JAR is not).

```bash
# one-time, if gradle-wrapper.jar is missing (Android Studio sync also generates it)
gradle wrapper --gradle-version 8.9

# configure (defaults match the RN .env.example; override in local.properties)
cp local.properties.example local.properties  # optional; defaults work for dev

./gradlew :app:assembleDebug      # debug APK (applicationId …bleunlock.dev)
./gradlew :app:assembleRelease    # release APK (com.anonymous.bleunlock)
./gradlew :app:testDebugUnitTest  # protocol parity fixtures (telemetry decode boundaries)
```

`local.properties` keys (all optional, shown with defaults):

```properties
sdk.dir=/path/to/Android/sdk           # required by AGP
AUTH_API_URL=http://127.0.0.1:8787
BLE_SERVICE_UUID=6e400001-b5a3-f393-e0a9-e50e24dcca9e
BLE_WRITE_CHARACTERISTIC_UUID=6e400002-b5a3-f393-e0a9-e50e24dcca9e
BLE_READ_CHARACTERISTIC_UUID=6e400003-b5a3-f393-e0a9-e50e24dcca9e
BLE_WRITE_TYPE=withoutResponse
SCAN_TIMEOUT_MS=10000
RESPONSE_TIMEOUT_MS=15000
NOTIFY_SETUP_DELAY_MS=700
LOG_SHARE_PASSWORD=
```

The dev backend is plain HTTP, so the app declares `usesCleartextTraffic=true`
(restrict it to a network-security-config domain list for production).

## Runtime flows

Permissions (BLUETOOTH_SCAN/CONNECT + location, POST_NOTIFICATIONS) → scan
(`YC<MAC>` name match) → connect → sSK handshake → CI1 → CW0 → settle-verify
wheel unlocked → hold link (keep-alive CI1+CW0 every 10s, telemetry IGS every
2.5s in the foreground) → stop (CI1 → CI0 → settle-verify wheel locked, bounded
attempts). The STOP action on the ride notification deep-links
`dogesh-unlocker://ride/end-confirm?rideID=…`, validated against the live ride
ID before the confirm dialog.

