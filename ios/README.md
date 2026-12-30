# Dogasur — native iOS app

A pure native iOS (Swift, SwiftUI, CoreBluetooth, ActivityKit) port of the Dogasur
React Native app — the companion app for YC e-bike locks. It scans for nearby
locks, unlocks them over BLE, and holds the ride link alive in the background.

iOS 16.2+, Swift 5.9, two targets: **Dogasur** (the app) and **RideWidgetExtension**
(the Live Activity / Dynamic Island widget).

## Build

1. Copy `Dogasur/Config/Secrets.example.swift` to `Dogasur/Config/Secrets.swift`
   and fill in your environment values (never commit the real file — CI injects it).
2. Open `Dogasur.xcodeproj` in Xcode 15+.
3. Select the **Dogasur** scheme and an iPhone device or simulator (iOS 16.2+).
4. Set your development team in *Signing & Capabilities* for on-device runs
   (simulator builds need no signing).
5. Build & run.

```bash
xcodebuild -project Dogasur.xcodeproj -scheme Dogasur \
  -destination 'generic/platform=iOS Simulator' \
  -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

Background Bluetooth (`bluetooth-central`), Live Activities, and BLE unlocks require a
physical device — the simulator has no Bluetooth.

## The YC v2 protocol (reimplemented in Swift)

- **Nonce** — 13 bytes derived from the lock MAC: `mac ‖ mac ‖ 0x00`, read from the
  advertisement name (`YC<mac>`).
- **Session key** — provisioned at build time (`Secrets.ycDefaultKeyHex`);
  the get-session-key response overwrites its last 4 bytes (TLV `0x80`).
- **Framing** — `"YA" + AES-CCM(msgLen + payload + CRC16) + "ED"`; responses arrive as
  `"YB" + AES-CTR(msgLen + payload + CRC16) + "ED"` (the lock's responses carry no CCM
  tag — pure CTR keystream). AES-CCM: 13-byte nonce, 4-byte tag, AAD `"yulu_connect"`.
- **Commands** — `sSK` handshake → `CI1` power-on → `CW0` unlock → `IGS` status →
  `CI0` lock. CRC-16/CCITT-FALSE seals every body.
- **Crypto** — `Data/Crypto/AesCore.swift` is a pure-Swift AES-128 block cipher; CCM and
  CTR are built over it (`AesCcm.swift`), CBC/NoPadding for the alternate probe modes
  (`AesCbc.swift`). Verified byte-for-byte against the React Native implementation
  (FIPS-197 vector, all command frames, all CBC mode frames, session-key apply,
  telemetry scales).

## Architecture (strict SOLID)

```
Dogasur/
├── Config/AppConfig.swift          # single source of truth for env values (SRP)
│   └── Secrets.swift               # build-time injected (git-ignored)
├── Domain/                         # models + protocols, framework-agnostic
│   ├── Models/                     # BleDevice, CryptoMode, VehicleTelemetry, Account, Ride, LogEntry
│   └── Interfaces/                 # BleClient, Logger/LogReader, AuthGateway, RideGateway (DIP)
├── Data/
│   ├── Crypto/                     # AesCore / AesCcm / AesCbc / ByteEncoding
│   ├── Protocol/                   # YcConstants, Crc16, YcSession, VehicleTelemetryParser
│   ├── Ble/CoreBluetoothClient.swift  # the ONLY type touching CBCentralManager
│   ├── Auth/                       # AuthApiClient, ApiAuthGateway, KeychainTokenStore
│   └── Rides/ApiRideGateway.swift
├── Services/
│   ├── RideEngine.swift            # the one engine, one durable intent, one outstanding command
│   ├── RideIntent.swift            # durable rider intent (starting/holding/stopping + revision)
│   ├── LockObservation.swift       # lock observation: per-field values + freshness + link epoch
│   ├── RideOutbox.swift            # reporting outbox: per-ride ordered events, stable event IDs
│   ├── RideKeeper.swift            # keep-alive policy (cadence, idle gap, drift)
│   ├── FrameReader.swift           # "YB…ED" reassembly; reply installed before the write
│   ├── RideReporter.swift          # outbox flush + admin-end watch
│   └── RideLiveStatus.swift        # Live Activity sink (+ staleDate)
├── Infrastructure/Logging/         # LogBus (off-wake-path delivery) + FileLogStore
├── DI/AppContainer.swift           # composition root — the only place concretes are wired
└── Presentation/                   # SwiftUI: screens, components, stores, motion, theme
```

### The eight load-bearing decisions

1. **Intent / Observation / Reporting separation** — three persisted facts:
   `RideIntent` (what the rider wants, with a monotonic revision), `LockObservation`
   (what the lock said, per-field, with freshness), `RideOutbox` (what the backend must
   hear, ordered per ride, stable IDs). A durable `stopping` intent survives process
   death without claiming the lock engaged — relaunch finishes the stop first.
2. **One engine, one outstanding command, one durable intent** — the app-lifetime
   `RideEngine` actor owns every transition
   (idle → scanning → connecting → discovering → handshaking → commanded → held →
   reconnecting → stopping → closed). UI, Live Activity, and reporting never acquire
   their own connection.
3. **Queue semantics** — the expected reply is installed before the write is submitted;
   one outstanding application command per link; ATT completion (write deadline) and the
   application-reply deadline are separate; work is stamped
   (rideID, intentRevision, linkEpoch, operationID) and stale-epoch callbacks are
   ignored; an expired ambiguous command poisons the stream → clean session boundary +
   status query before any further write.
4. **STOP precedence** — the fence (higher `.stopping` revision) is committed BEFORE any
   mutating write; possible-actuation is journaled before dispatch; queued
   start/renewal/repair is cancelled by intent re-check before every physical write; a
   write on the wire is drained or its epoch abandoned; no old completion may schedule
   CW0 (renewals only schedule from notification wakes); duplicate STOPs join one
   operation (`stopTask`).
5. **iOS wake path (lock-driven keep-alive)** — `CBCentralManager` with the
   `dogasur.central` restoration ID on a private serial queue. A notification wake is
   processed on the engine executor inside the wake window: validate epoch+intent →
   classify the complete telemetry record → submit the renewal write on the same
   executor → publish the sample (off-path). No UI hop, no HTTP, no file flush, no
   phone timer on this path. State restoration rebuilds transport state only; the
   persisted session key is validated with a status query, else a clean re-handshake.
   Silence while suspended is evaluated at the next legitimate execution opportunity
   (foreground transition, callback wake), never by a suspended watchdog.
6. **Recover-on-drift** — same authorized unexpired holding ride, current-epoch
   evidence, no stop fence: CI1 → CW0 → verify unlocked+on via IGS; bounded; repeated
   drift escalates to reconnect (actionable failure).
7. **Telemetry/freshness** — samples carry (rideID, linkEpoch, receiveSeq, UTC +
   monotonic uptime). A missing field does not refresh the previous value. Stale/unknown
   renders as "—", never 0: the gauge coalesces to ≤4 Hz, transitions publish
   immediately, and the Live Activity renders dashes past `staleDate`.
8. **Background contract** — per engine state: idle/scanning releases scan work;
   connecting/discovering/handshaking continue the persisted start on delegate wakes;
   commanded continues the committed sequence; held stays subscribed and ACKs on wakes;
   reconnecting keeps a pending connection request and evaluates on callbacks; stopping
   preserves the fence and uses wakes to lock+verify; closed ends the Live Activity and
   releases the session. Pending STOP has precedence over everything on relaunch.

## The signature instrument

The Nearby listening dial and the Ride battery gauge are the same rim
(`Presentation/Components/InstrumentDial.swift`): scan state = concentric rings + a
1.5-unit acid sweep (one revolution/2400ms, 24° trailing decay sector, one pulse per
revolution) + the M04 scan-start ring expansion; on confirmed unlock the rim opens 80°
at six over 360ms (M09) — the gap holds the charge reading, the center holds speed.
Hold-to-stop (M15) is a real-time 1100ms fill with dual-label mask. Motion contract:
base 240 / fast 160 / large 360, entrance (0.20,0.80,0.20,1), exit (0.40,0,1,1),
in-place (0.20,0,0,1); touch spring (mass .9, stiffness 260, damping 22); panel spring
(mass 1, stiffness 320, damping 34, velocity capped 1600/s).

## Known limitations

- The CoreSimulator runtime on the build machine must match Xcode for simulator
  destinations; device builds are unaffected.
- After an app relaunch, a restored ride's server record is matched by
  `RideReporter.isCurrentRide` (name + start window) rather than re-reported, so the
  "previous ride still open" banner remains the way to close it server-side if the
  phone died mid-ride.
