import Foundation

struct LockNotice: Equatable {
    let deviceId: String
    let name: String
}

/// A ride that has already started. The timer is anchored to `startedAt`.
struct ActiveRide: Equatable {
    let device: BleDevice
    let name: String
    let startedAt: Int64
}

/// Scan, unlock, ride, and stop nearby locks — the useUnlock port. The session key and
/// commands are fixed; the only lock-specific input is the MAC from the advertisement.
@MainActor
final class RideStore: ObservableObject {
    @Published var nearbyLocks: [BleDevice] = []
    @Published var selectedId: String?
    @Published var scanning = false
    @Published var nothingFound = false
    @Published var busyKey: String?
    @Published var error: String?
    @Published var notice: LockNotice?
    @Published var ride: ActiveRide?
    @Published var engineSnapshot: EngineSnapshot?
    /// STOP has its own admission path, independent of presentation busy state.
    /// Conflicting actions are disabled while a STOP is pending; duplicate STOPs join.
    @Published var stopPending = false

    private let engine: RideEngine
    private let reporter: any RideReporting
    private let telemetry: TelemetryStore
    private let logger: any Logger
    private var busy = false
    private var remoteEndPending = false
    private var unsubscribeEngine: (@Sendable () -> Void)?

    init(engine: RideEngine, reporter: any RideReporting, telemetry: TelemetryStore, logger: any Logger) {
        self.engine = engine
        self.reporter = reporter
        self.telemetry = telemetry
        self.logger = logger
        Task { @MainActor [weak self] in
            self?.unsubscribeEngine = await engine.onState { [weak self] snapshot in
                Task { @MainActor in
                    self?.applySnapshot(snapshot)
                }
            }
        }
    }

    private func applySnapshot(_ snapshot: EngineSnapshot) {
        engineSnapshot = snapshot
        let riding = snapshot.rideID != nil
        telemetry.setLinkState(broken: riding && !snapshot.linkAlive, reconnecting: snapshot.state == .reconnecting)
        // Adopt a ride the engine restored across a relaunch (the store was not involved).
        if ride == nil, let device = snapshot.heldDevice, let startedAt = snapshot.rideStartedAt, riding, snapshot.state != .stopping {
            let restored = ActiveRide(device: device, name: ycLabel(device.name) ?? device.name ?? "Dogasur", startedAt: startedAt)
            ride = restored
            logger.ok("ride restored for \(restored.name) — timer running, link held")
        }
        // The engine closed the ride without the store (e.g. a failed bootstrap restore).
        if ride != nil, !riding, !busy, snapshot.state != .stopping {
            endLocalRide(notice: true)
        }
    }

    func scanNearbyLocks() {
        guard !busy, !scanning, ride == nil, !stopPending else {
            logger.info("scan skipped (busy=\(busy), scanning=\(scanning), ride=\(ride?.name ?? "none"))")
            return
        }
        scanning = true
        error = nil
        nothingFound = false
        nearbyLocks = []
        selectedId = nil
        Task {
            defer {
                scanning = false
            }
            do {
                logger.info("scan started")
                let locks = await engine.scanNearby { [weak self] found in
                    Task { @MainActor in
                        self?.applyFound(found)
                    }
                }
                applyFound(locks)
                logger.info("scan finished with \(locks.count) device(s): \(locks.map { "\($0.name ?? $0.id) rssi=\($0.rssi.map(String.init) ?? "n/a")" }.joined(separator: ", "))")
                if locks.isEmpty {
                    notice = nil
                    nothingFound = true
                }
            }
        }
    }

    private func applyFound(_ found: [BleDevice]) {
        nearbyLocks = found
        if let current = selectedId, found.contains(where: { $0.id == current }) {
            return
        }
        selectedId = found.first?.id
        if !found.isEmpty {
            error = nil
        }
    }

    func selectLock(_ deviceId: String) {
        selectedId = deviceId
    }

    func unlockNearbyDevice(_ device: BleDevice) {
        guard !busy, !stopPending else {
            logger.info("unlock skipped, another action is in progress (\(device.name ?? device.id))")
            return
        }
        if scanning {
            logger.info("unlock tapped during a scan — stopping the scan for \(device.name ?? device.id)")
            scanning = false
            Task { await engine.stopScan() }
        }
        busy = true
        busyKey = "\(device.id):unlock"
        error = nil
        logger.info("unlock tapped \(device.name ?? device.id) id=\(device.id) rssi=\(device.rssi.map(String.init) ?? "n/a")")
        Task {
            defer { releaseBusy() }
            do {
                let result = try await engine.startRide(device: device, mode: .working)
                let name = ycLabel(device.name) ?? ycLabel(result.deviceName) ?? result.deviceName ?? device.name ?? "Dogasur"
                let next = ActiveRide(device: device, name: name, startedAt: epochMs())
                ride = next
                notice = nil
                error = nil
                logger.ok("ride started for \(name) — timer running, link held")
                Haptics.success()
                let rideID = await engine.snapshot().rideID ?? UUID()
                reporter.started(RideStart(deviceName: name, deviceId: device.id, startedAt: next.startedAt), rideID: rideID) { [weak self] in
                    Task { @MainActor in
                        self?.endFromAdmin()
                    }
                }
            } catch {
                logger.error("unlock failed (\(error.localizedDescription)) — ride was not started")
                self.error = plainBleError(error, fallback: "Could not unlock it. Move closer and try again.")
            }
        }
    }

    func unlockAgain() {
        guard let active = ride, !busy, !stopPending else {
            logger.info("unlock again skipped (ride=\(ride?.name ?? "none"), busy=\(busy))")
            return
        }
        busy = true
        busyKey = "\(active.device.id):unlock"
        error = nil
        let elapsedSec = (epochMs() - active.startedAt) / 1000
        logger.info("unlock again tapped \(active.name) elapsed=\(elapsedSec)s — timer stays, keep-alive restarts after success")
        Task {
            defer { releaseBusy() }
            do {
                _ = try await engine.startRide(device: active.device, mode: .working)
                logger.ok("unlock again succeeded for \(active.name) after \(elapsedSec)s — timer unchanged")
                error = nil
            } catch {
                logger.error("unlock again failed (\(error.localizedDescription)) — ride stays on screen")
                self.error = plainBleError(error, fallback: "Could not unlock it. Move closer and try again.")
            }
        }
    }

    func stopRide() {
        guard let active = ride else {
            logger.info("stop skipped (ride=\(ride?.name ?? "none"))")
            return
        }
        guard !stopPending else {
            // Duplicate STOPs join the one in-flight operation.
            logger.info("stop already pending — joining")
            return
        }
        stopPending = true
        busy = true
        busyKey = "\(active.device.id):lock"
        error = nil
        let elapsedSec = (epochMs() - active.startedAt) / 1000
        logger.info("stop tapped \(active.name) id=\(active.device.id) elapsed=\(elapsedSec)s")
        Task {
            defer {
                stopPending = false
                releaseBusy()
            }
            do {
                try await engine.stopRide()
                logger.ok("ride stopped for \(active.name) after \(elapsedSec)s")
                reporter.stopped(endedAt: epochMs())
                endLocalRide(notice: true)
                Haptics.success()
            } catch {
                logger.error("stop failed (\(error.localizedDescription)) — ride and timer stay on screen")
                self.error = plainBleError(error, fallback: "Could not stop the ride. Move closer and try again. Your ride is still running.")
            }
        }
    }

    func endRideOnServer() async throws {
        guard let active = ride, !busy, !stopPending else {
            logger.info("server-only end skipped (ride=\(ride?.name ?? "none"), busy=\(busy))")
            throw RideEngineError.stepFailed("Another action is in progress. Try again in a moment.")
        }
        busy = true
        busyKey = "\(active.device.id):server-end"
        error = nil
        let elapsedSec = (epochMs() - active.startedAt) / 1000
        logger.info("server-only end tapped \(active.name) elapsed=\(elapsedSec)s")
        defer { releaseBusy() }
        do {
            try await reporter.stopNow(endedAt: epochMs())
            await engine.dropHeldRide()
            logger.ok("ride ended on server only for \(active.name) after \(elapsedSec)s")
            endLocalRide(notice: true)
        } catch {
            logger.error("server-only end failed (\(error.localizedDescription)) — ride stays on screen")
            self.error = "Could not end the ride on the server. Check your connection and try again."
            throw error
        }
    }

    /// An admin closed this ride on the server: release the link here.
    private func endFromAdmin() {
        guard let active = ride else {
            remoteEndPending = false
            return
        }
        if busy {
            remoteEndPending = true
            return
        }
        remoteEndPending = false
        busy = true
        busyKey = "remote-end"
        error = nil
        logger.info("ride ended by an admin for \(active.name) — releasing the link")
        Task {
            defer { releaseBusy() }
            do {
                try await engine.endHeldRide()
                if ride?.device.id == active.device.id {
                    endLocalRide(notice: true)
                }
            } catch {
                logger.error("remote end failed (\(error.localizedDescription))")
                self.error = "An admin ended this ride, but it did not finish here. Tap Stop ride."
            }
        }
    }

    private func endLocalRide(notice: Bool) {
        guard let active = ride else { return }
        ride = nil
        if notice {
            self.notice = LockNotice(deviceId: active.device.id, name: active.name)
        }
        telemetry.reset()
    }

    private func releaseBusy() {
        busyKey = nil
        busy = false
        if remoteEndPending {
            remoteEndPending = false
            endFromAdmin()
        }
    }

    func isActiveRide(_ record: RideRecord) -> Bool {
        guard ride != nil else { return false }
        return reporter.isCurrentRide(record)
    }

    private func ycLabel(_ value: String?) -> String? {
        guard let value, value.range(of: "^YC[0-9A-F]{12}$", options: [.regularExpression, .caseInsensitive]) != nil else { return nil }
        return value
    }
}
