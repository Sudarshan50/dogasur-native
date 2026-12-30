import Foundation
import UIKit

/// Composition root. Concrete implementations are wired only here.
@MainActor
final class AppContainer: ObservableObject {
    let logger: LogBus
    let fileLogStore: FileLogStore
    let ble: CoreBluetoothClient
    let engine: RideEngine
    let observation: LockObservationStore
    let rideLiveStatus: RideLiveStatus
    let rideReporter: RideReporter
    let authGateway: ApiAuthGateway
    let rideGateway: ApiRideGateway

    let authStore: AuthStore
    let bleAccessStore: BleAccessStore
    let telemetryStore: TelemetryStore
    let rideStore: RideStore
    let shareLogsStore: ShareLogsStore

    private(set) var bootstrapped = false

    init() {
        let logBus = LogBus()
        let fileLogStore = FileLogStore()
        logger = logBus
        self.fileLogStore = fileLogStore
        _ = logBus.subscribe { entry in
            fileLogStore.append(entry)
        }

        let ble = CoreBluetoothClient(logger: logBus)
        self.ble = ble

        let observation = LockObservationStore()
        self.observation = observation
        let intentStore = RideIntentStore()
        let engine = RideEngine(
            ble: ble,
            options: RideEngineOptions(
                target: BleWriteTarget(serviceUuid: AppConfig.bleServiceUuid, characteristicUuid: AppConfig.bleCharacteristicUuid),
                readCharacteristicUuid: AppConfig.bleReadCharacteristicUuid,
                writeType: AppConfig.bleWriteType,
                scanTimeoutMs: AppConfig.scanTimeoutMs,
                responseTimeoutMs: AppConfig.responseTimeoutMs,
                notifySetupDelayMs: AppConfig.notifySetupDelayMs,
                logger: logBus
            ),
            intentStore: intentStore,
            observation: observation
        )
        self.engine = engine

        let liveStatus = RideLiveStatus()
        rideLiveStatus = liveStatus
        Task { await engine.setLiveStatus(liveStatus) }
        Task {
            _ = await observation.subscribe {
                Task {
                    if let sample = await observation.latest() {
                        liveStatus.ingest(sample)
                    }
                }
            }
        }

        let tokens = KeychainTokenStore()
        let api = AuthApiClient(baseUrl: AppConfig.authApiUrl, tokens: tokens, logger: logBus, clientVersion: AppConfig.clientVersion)
        let authGateway = ApiAuthGateway(api: api, tokens: tokens, logger: logBus)
        self.authGateway = authGateway
        let rideGateway = ApiRideGateway(api: api)
        self.rideGateway = rideGateway
        rideReporter = RideReporter(rides: rideGateway, outbox: RideOutbox(), logger: logBus)

        authStore = AuthStore(auth: authGateway)
        bleAccessStore = BleAccessStore(ble: ble)
        telemetryStore = TelemetryStore()
        rideStore = RideStore(engine: engine, reporter: rideReporter, telemetry: telemetryStore, logger: logBus)
        shareLogsStore = ShareLogsStore(fileLogStore: fileLogStore)
        telemetryStore.bind(observation: observation)
    }

    /// Engine relaunch evaluation, driven from the app lifecycle (not view appearance):
    /// durable stopping intent first, then holding, then starting. After reconciliation,
    /// the reporter rebinds to any surviving ride (no duplicate start) and protected-data
    /// availability retries a blocked read.
    func bootstrapEngine() {
        guard !bootstrapped else { return }
        bootstrapped = true
        Task {
            await engine.bootstrap()
            let snapshot = await engine.snapshot()
            if let rideID = snapshot.rideID, let device = snapshot.heldDevice, let startedAt = snapshot.rideStartedAt, snapshot.state != .stopping {
                rideReporter.rebindRestored(ride: RideStart(deviceName: device.name ?? "Dogasur", deviceId: device.id, startedAt: startedAt), rideID: rideID, onEndedRemotely: nil)
            }
        }
        NotificationCenter.default.addObserver(
            forName: UIApplication.protectedDataDidBecomeAvailableNotification,
            object: nil,
            queue: .main
        ) { _ in
            Task {
                await self.engine.retryBootstrapIfNeeded()
            }
        }
    }

    /// Fresh stores for the account panel (scoped ride logs + admin fleet).
    func makeRideLogStore(mine: Bool) -> RideLogStore {
        RideLogStore(rides: rideGateway, mine: mine)
    }

    func makeFleetStore() -> FleetStore {
        FleetStore(engine: engine, ble: ble, rides: rideGateway)
    }
}
