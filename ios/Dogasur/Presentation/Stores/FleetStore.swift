import Foundation

struct FleetBike: Identifiable, Equatable {
    let id: String
    let title: String
    let detail: String
    let rssi: Int?
    let inRange: Bool
    let inUse: Bool
    var outcome: String?
}

/// The useFleet port: the admin Fleet scan watches nearby bikes until an unlock or lock
/// needs the radio, then pauses, talks to one bike at a time, and watches again.
@MainActor
final class FleetStore: ObservableObject {
    @Published var bikes: [FleetBike] = []
    @Published var nearbyCount = 0
    @Published var scanning = false
    @Published var acting = false
    @Published var actingId: String?
    @Published var status: String?
    @Published var error: String?

    private static let heardWithinMs: Int64 = 12_000
    private static let unreachable = "That did not finish. Move closer and try again."

    private let engine: RideEngine
    private let ble: any BleClient
    private let rides: any RideGateway
    private var watch: BleScanWatch?
    private var devices: [BleDevice] = []
    private var targets: [String: (device: BleDevice, rideId: String?, title: String)] = [:]

    init(engine: RideEngine, ble: any BleClient, rides: any RideGateway) {
        self.engine = engine
        self.ble = ble
        self.rides = rides
    }

    /// `scan` is false while Bluetooth is not ready or another radio action is running.
    /// `active` is the open rides, so a bike in use shows its rider. `ownRide` identifies
    /// the admin's own active ride on this phone so Fleet never locks it under them.
    func setScan(_ scan: Bool, active: [RideRecord], ownRide: (id: String, name: String)?) {
        self.active = active
        self.ownRide = ownRide
        if scan && watch == nil && !acting {
            startWatching()
        } else if !scan, watch != nil {
            stopWatching()
        }
        presentBikes()
    }

    private var active: [RideRecord] = []
    private var ownRide: (id: String, name: String)?

    private func startWatching() {
        error = nil
        Task {
            do {
                watch = try await ble.watchYcLocks(windowMs: FleetStore.heardWithinMs) { [weak self] found in
                    Task { @MainActor in
                        self?.devices = found
                        self?.presentBikes()
                    }
                }
                scanning = true
            } catch {
                self.error = plainBleError(error, fallback: "Could not scan. Check Bluetooth and reopen Fleet.")
            }
        }
    }

    private func stopWatching() {
        let current = watch
        watch = nil
        scanning = false
        error = nil
        devices = []
        Task {
            await current?.stop()
        }
        presentBikes()
    }

    private func presentBikes() {
        let byName = Dictionary(uniqueKeysWithValues: active.map { ($0.deviceName.uppercased(), $0) })
        let ownName = ownRide?.name.uppercased()
        var seen = Set<String>()
        var nearby = devices.map { device -> FleetBike in
            let key = (device.name ?? "").uppercased()
            if !key.isEmpty { seen.insert(key) }
            let ride = key.isEmpty ? nil : byName[key]
            let isOwn = ownRide != nil && (device.id == ownRide!.id || (!key.isEmpty && key == ownName))
            return FleetBike(
                id: device.id,
                title: ride?.riderName ?? device.name ?? "Dogasur",
                detail: isOwn
                    ? "\(device.name ?? "Dogasur") · Your ride"
                    : ride != nil
                        ? "\(device.name ?? "Dogasur") · \(signalLabel(device.rssi))"
                        : signalLabel(device.rssi),
                rssi: device.rssi,
                inRange: !isOwn,
                inUse: ride != nil || isOwn,
                outcome: bikes.first(where: { $0.id == device.id })?.outcome
            )
        }
        nearby.sort { ($0.inUse ? 1 : 0) > ($1.inUse ? 1 : 0) || (($0.rssi ?? -999) > ($1.rssi ?? -999)) }
        let away = active
            .filter { !seen.contains($0.deviceName.uppercased()) }
            .map { ride in
                let isOwn = ownName != nil && ride.deviceName.uppercased() == ownName
                return FleetBike(
                    id: "away-\(ride.id)",
                    title: ride.riderName,
                    detail: isOwn ? "\(ride.deviceName) · Your ride" : "\(ride.deviceName) · Not in range",
                    rssi: nil,
                    inRange: false,
                    inUse: true,
                    outcome: nil
                )
            }
        bikes = nearby + away
        nearbyCount = bikes.filter(\.inRange).count

        targets = Dictionary(uniqueKeysWithValues: devices.map { device in
            let ride = byName[(device.name ?? "").uppercased()]
            return (device.id, (device, ride?.id, ride?.riderName ?? device.name ?? "Dogasur"))
        })
    }

    func unlock(_ id: String) { run(kind: "unlock", ids: [id]) }
    func lock(_ id: String) { run(kind: "lock", ids: [id]) }
    func unlockAll() { run(kind: "unlock", ids: bikes.filter(\.inRange).map(\.id)) }
    func lockAll() { run(kind: "lock", ids: bikes.filter(\.inRange).map(\.id)) }

    private func run(kind: String, ids: [String]) {
        guard !acting, !ids.isEmpty else { return }
        acting = true
        error = nil
        let currentWatch = watch
        watch = nil
        scanning = false
        Task {
            await currentWatch?.stop()
        }
        Task {
            var done = 0
            var failed = 0
            var endedRide = false
            var rideLeftOpen = false
            defer {
                acting = false
                actingId = nil
                let verb = kind == "unlock" ? "Unlocked" : "Locked"
                let summary = failed == 0 ? "\(verb) \(done)" : "\(verb) \(done). \(failed) could not be reached."
                status = ids.count > 1 ? summary + (rideLeftOpen ? " Some rides are still open." : "") : done == 1 ? nil : summary
                if endedRide {
                    // The caller refreshes the admin log.
                    NotificationCenter.default.post(name: .fleetDidEndRide, object: nil)
                }
                startWatching()
            }
            for id in ids {
                guard let target = targets[id] else { continue }
                actingId = id
                status = "\(kind == "unlock" ? "Unlocking" : "Locking") \(target.title)"
                do {
                    if kind == "unlock" {
                        _ = try await engine.fleetUnlock(device: target.device)
                    } else {
                        _ = try await engine.fleetLock(device: target.device)
                    }
                } catch {
                    failed += 1
                    setOutcome(id, plainBleError(error, fallback: FleetStore.unreachable))
                    continue
                }
                done += 1
                var outcome = kind == "unlock" ? "Unlocked" : "Locked"
                if kind == "lock", let rideId = target.rideId {
                    do {
                        try await rides.end(rideId: rideId)
                        endedRide = true
                    } catch {
                        rideLeftOpen = true
                        outcome = "Locked, but the ride is still open. Lock it again to close it."
                    }
                }
                setOutcome(id, outcome)
            }
        }
    }

    private func setOutcome(_ id: String, _ outcome: String) {
        guard let index = bikes.firstIndex(where: { $0.id == id }) else { return }
        bikes[index].outcome = outcome
    }
}

extension Notification.Name {
    static let fleetDidEndRide = Notification.Name("fleetDidEndRide")
}
