import Foundation

enum QueuePriority: Int, Comparable, Sendable {
    case high = 0
    case normal = 1
    case low = 2

    static func < (lhs: QueuePriority, rhs: QueuePriority) -> Bool {
        lhs.rawValue < rhs.rawValue
    }
}

enum RideEngineState: String, Sendable {
    case idle
    case scanning
    case connecting
    case discovering
    case handshaking
    case commanded
    case held
    case reconnecting
    case stopping
    case closed
}

struct EngineSnapshot: Sendable {
    let state: RideEngineState
    let heldDevice: BleDevice?
    let rideID: UUID?
    let rideStartedAt: Int64?
    let intentRevision: Int
    /// The GATT link is up right now. A known-broken link (false while riding) invalidates
    /// readings immediately — lock state is never inferred from the absence of a connection.
    let linkAlive: Bool
}

enum RideEngineError: Error, Equatable {
    case staleFence
    case poisoned
    case noRideToStop
    case stepFailed(String)
    case verifyFailed
}

struct CommandStep: Sendable {
    let command: [UInt8]
    let label: String
    /// Mutating commands (CI1/CI0/CW0) are journaled before dispatch; status reads are not.
    let mutating: Bool
}

private let ci1 = CommandStep(command: YC.powerOnData, label: "power-on \"CI1\"", mutating: true)
private let cw0 = CommandStep(command: YC.unlockData, label: "unlock \"CW0\"", mutating: true)
private let ci0 = CommandStep(command: YC.lockData, label: "lock \"CI0\"", mutating: true)
private let igs = CommandStep(command: YC.getStatusData, label: "status \"IGS\"", mutating: false)

/// Power-on FIRST: CW0 only keeps the wheel unlocked — it does not keep the ignition on,
/// so a bike that idle-powered-off stays off forever.
private let keepAliveSteps = [ci1, cw0]
private let openSteps = [ci1, cw0]
/// The lock ("CI0") only engages while the bike is powered on, so power on first
/// ("CI1", a no-op if the bike is already on). Never sends CW0 here.
private let stopSteps = [ci1, ci0]
private let controlSuccessStatuses: Set<String> = ["OK", "IS"]

private let statusTimeoutMs: Int64 = 4_000
/// The wheel bolt lands ~6-8s after CI0, so one IGS read is never enough — poll until it settles.
private let settleVerifyMs: Int64 = 12_000
private let settlePollMs: Int64 = 1_000

func describeDevice(_ device: BleDevice) -> String {
    "\(device.name ?? "unnamed") id=\(device.id) rssi=\(device.rssi.map(String.init) ?? "n/a")"
}

func describeOnOff(_ value: Int?) -> String {
    guard let value else { return "?" }
    return value == 1 ? "on" : value == 0 ? "off" : String(value)
}

func describeWheel(_ value: Int?) -> String {
    guard let value else { return "?" }
    return value == 1 ? "locked" : value == 0 ? "unlocked" : String(value)
}

/// The 6-byte MAC the session nonce derives from. Locks advertise their MAC in the
/// name ("YC<mac>"); the CoreBluetooth UUID in `device.id` is unusable as a nonce source.
func macForNonce(_ device: BleDevice) -> String {
    if let name = device.name, let match = name.range(of: "^YC([0-9A-F]{12})$", options: [.regularExpression, .caseInsensitive]) {
        return String(name[match].dropFirst(2))
    }
    return device.id
}

struct RideEngineOptions: Sendable {
    let target: BleWriteTarget
    let readCharacteristicUuid: String
    let writeType: BleWriteType
    let scanTimeoutMs: Int64
    let responseTimeoutMs: Int64
    let notifySetupDelayMs: Int64
    let logger: (any Logger)?
}

private struct HeldLink {
    let device: BleDevice
    let mode: CryptoMode
    let session: YcSession
    let reader: FrameReader
    let unsubscribe: @Sendable () -> Void
    let unwatch: @Sendable () -> Void
    /// The link epoch. Stale-epoch callbacks are ignored, and a newer link is never
    /// cancelled by an older release.
    let epoch: Int
    let connectionToken: Int
}

/// Every queued or in-flight work item is stamped; intent is re-checked before every
/// physical write, and stale-epoch/revision work aborts instead of touching the link.
private struct OpStamp: Sendable {
    enum Kind: Sendable { case start, renewal, repair, status, stop, fleet }
    let rideID: UUID?
    let revision: Int
    let linkEpoch: Int
    let operationID: UUID
    let kind: Kind
}

/// The single app-lifetime engine. It owns every state transition
/// (idle → scanning → connecting → discovering → handshaking → commanded → held →
/// reconnecting → stopping → closed) and is the only serial executor that ever touches
/// the GATT link: UI, Live Activity, and reporting never acquire their own connection.
///
/// Work-queue semantics are engine state (one outstanding application command per link):
/// the expected reply is installed before the write is submitted, ATT completion and
/// application-reply deadlines are separate, and an expired ambiguous command poisons the
/// stream (→ clean session boundary + status query before any further write).
actor RideEngine {
    private let ble: any BleClient
    private let options: RideEngineOptions
    private let keeper = RideKeeper.standard
    private let intentStore: RideIntentStore
    let observation: LockObservationStore

    private var liveStatus: (any RideLiveStatusProtocol)?

    // MARK: work queue (engine state — runs on this actor, no second executor)

    private struct WorkItem {
        let label: String
        let priority: QueuePriority
        let execute: () async throws -> Void
    }

    /// The continuation is installed as part of enqueueing, on the engine actor, BEFORE
    /// the work item exists — the handoff can never lose a wakeup.
    private final class ResultBox<T>: @unchecked Sendable {
        private var continuation: CheckedContinuation<T, any Error>?

        func install(_ continuation: CheckedContinuation<T, any Error>) {
            self.continuation = continuation
        }

        func resolve(_ result: Result<T, any Error>) {
            continuation?.resume(with: result)
            continuation = nil
        }
    }

    private var pendingWork: [WorkItem] = []
    private var workRunning = false

    private func enqueue<T>(_ label: String, _ priority: QueuePriority, _ task: @escaping () async throws -> T) async throws -> T {
        let box = ResultBox<T>()
        return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<T, any Error>) in
            box.install(continuation)
            insert(WorkItem(label: label, priority: priority) {
                do {
                    box.resolve(.success(try await task()))
                } catch {
                    box.resolve(.failure(error))
                    throw error
                }
            })
            log(.info, "BLE: queued \"\(label)\" (\(workDepth) waiting)")
            if !workRunning {
                workRunning = true
                // Unstructured task created on this actor: the pump stays on the engine executor.
                Task { await self.pumpWork() }
            }
        }
    }

    private var workDepth: Int {
        pendingWork.count + (workRunning ? 1 : 0)
    }

    private func insert(_ item: WorkItem) {
        var index = pendingWork.count
        while index > 0 && pendingWork[index - 1].priority > item.priority {
            index -= 1
        }
        pendingWork.insert(item, at: index)
    }

    private func pumpWork() async {
        while !pendingWork.isEmpty {
            let next = pendingWork.removeFirst()
            let started = epochMs()
            log(.info, "BLE: start \"\(next.label)\"")
            do {
                try await next.execute()
            } catch {
                log(.error, "BLE: \"\(next.label)\" failed after \(epochMs() - started)ms (\(error.localizedDescription))")
            }
            log(.info, "BLE: finished \"\(next.label)\" in \(epochMs() - started)ms (\(pendingWork.count) still waiting)")
        }
        workRunning = false
    }

    /// Lets a running low-priority task (fleet op) yield at safe boundaries so a queued
    /// stop or renewal runs immediately without breaking single-command serialization.
    private func drainHigherThan(_ priority: QueuePriority) async {
        while let first = pendingWork.first, first.priority < priority {
            pendingWork.removeFirst()
            let started = epochMs()
            log(.info, "BLE: start \"\(first.label)\" (yield)")
            do {
                try await first.execute()
            } catch {
                log(.error, "BLE: \"\(first.label)\" failed after \(epochMs() - started)ms (\(error.localizedDescription))")
            }
        }
    }

    // MARK: engine state

    private var state: RideEngineState = .idle
    private var intent: RideIntent?
    private var link: HeldLink?
    private var linkEpochCounter = 0
    private var heldDevice: BleDevice?
    private var heldMode: CryptoMode?
    private var lastRenewalAt: Int64 = 0
    /// Last inbound notification (or proven-liveness event) — the idle-gap clock, evaluated
    /// only at legitimate execution opportunities (never by a suspended watchdog).
    private var lastActivityAt: Int64 = 0
    private var renewalPending = false
    private var telemetryPending = false
    private var recoveryPending = false
    private var driftPending = false
    private var consecutiveDriftFailures = 0
    private var appActive = true
    private var activeBackgroundOp = false
    private var activeSequenceReader: FrameReader?
    private var recoverSleepWake: (() -> Void)?
    private var telemetryTask: Task<Void, Never>?
    private var stopTask: Task<Void, any Error>?
    private var liveStatusStartedFor: String?
    private var bootstrapped = false
    private var stateListeners: [UUID: @Sendable (EngineSnapshot) -> Void] = [:]

    init(ble: any BleClient, options: RideEngineOptions, intentStore: RideIntentStore, observation: LockObservationStore) {
        self.ble = ble
        self.options = options
        self.intentStore = intentStore
        self.observation = observation
    }

    func setLiveStatus(_ liveStatus: any RideLiveStatusProtocol) {
        self.liveStatus = liveStatus
    }

    private func log(_ level: LogLevel, _ message: String) {
        options.logger?.log(level, message)
    }

    // MARK: publication

    func onState(_ listener: @escaping @Sendable (EngineSnapshot) -> Void) -> @Sendable () -> Void {
        let id = UUID()
        stateListeners[id] = listener
        listener(snapshot())
        return { [weak self] in
            Task { await self?.removeStateListener(id) }
        }
    }

    private func removeStateListener(_ id: UUID) {
        stateListeners.removeValue(forKey: id)
    }

    func snapshot() -> EngineSnapshot {
        EngineSnapshot(
            state: state,
            heldDevice: heldDevice,
            rideID: intent?.rideID,
            rideStartedAt: intent?.startedAt,
            intentRevision: intent?.revision ?? 0,
            linkAlive: link != nil
        )
    }

    private func publish() {
        let snapshot = snapshot()
        for listener in stateListeners.values {
            listener(snapshot)
        }
    }

    private func setState(_ next: RideEngineState) {
        guard state != next else { return }
        state = next
        publish()
    }

    // MARK: intent

    /// Fence-critical commits (durable `.starting`/`.holding`/`.stopping` and every
    /// possible-actuation journal) land on disk before any mutating write is dispatched —
    /// and a commit that cannot be confirmed inhibits actuation by throwing.
    private func commitIntentDurable(_ next: RideIntent) async throws {
        intent = next
        do {
            try await intentStore.commit(next)
        } catch {
            log(.error, "BLE: durable intent commit failed (\(error.localizedDescription)) — actuation inhibited")
            throw error
        }
        publish()
    }

    /// The stop fence: latched the moment a higher `.stopping` revision is committed.
    private var stopFenced: Bool {
        intent?.phase == .stopping
    }

    /// Re-checked before EVERY physical write. The stop op itself always passes; anything
    /// stamped before the fence (or for a dead ride) aborts instead of touching the link.
    private func fenceAllows(_ stamp: OpStamp) -> Bool {
        guard stamp.kind != .stop else { return true }
        if stamp.rideID != intent?.rideID { return false }
        if let intent, intent.phase == .stopping, stamp.revision < intent.revision { return false }
        return true
    }

    private func stamp(_ kind: OpStamp.Kind) -> OpStamp {
        OpStamp(
            rideID: intent?.rideID,
            revision: intent?.revision ?? 0,
            linkEpoch: link?.epoch ?? 0,
            operationID: UUID(),
            kind: kind
        )
    }

    // MARK: bootstrap (relaunch evaluation — pending STOP has precedence over everything)

    /// Durable state unknown (unreadable/corrupt journal) inhibits actuation until a
    /// retry succeeds — it is never read as "no ride".
    private var durableStateUnknown = false

    func bootstrap() async {
        guard !bootstrapped else { return }
        bootstrapped = true
        let stored: RideIntentStore.ReadResult
        do {
            stored = try await intentStore.current()
        } catch {
            log(.error, "BLE: durable ride state is unavailable (\(error.localizedDescription)) — actuation inhibited until it can be read")
            durableStateUnknown = true
            publish()
            return
        }
        guard case let .found(persisted) = stored else {
            setState(.idle)
            return
        }
        intent = persisted
        let device = BleDevice(id: persisted.deviceId, name: persisted.deviceName, rssi: nil)
        heldDevice = device
        heldMode = persisted.mode
        await resumeIntent(persisted, device: device)
        publish()
    }

    /// Retried when durable state was unavailable (e.g. protected data just became available).
    func retryBootstrapIfNeeded() async {
        guard durableStateUnknown else { return }
        durableStateUnknown = false
        bootstrapped = false
        log(.info, "BLE: retrying durable state read")
        await bootstrap()
    }

    private func resumeIntent(_ persisted: RideIntent, device: BleDevice) async {
        switch persisted.phase {
        case .stopping:
            log(.warn, "BLE: relaunch with a durable stopping intent — finishing the stop first")
            try? await finishStop()
        case .starting:
            log(.warn, "BLE: relaunch with a committed start — continuing the sequence")
            do {
                _ = try await performStart(device: device, mode: persisted.mode, rideID: persisted.rideID, startedAt: persisted.startedAt, baseRevision: persisted.revision)
            } catch {
                // A connectivity failure does not erase an unresolved ride: the intent
                // persists and the next foreground transition retries the reconciliation.
                log(.error, "BLE: committed start could not continue (\(error.localizedDescription)) — intent preserved")
                restoreUnresolved = true
                setState(.idle)
            }
        case .holding:
            await restoreHold(persisted, device: device)
        }
    }

    /// State restoration rebuilt transport state only. Session continuity must be
    /// validated with a status query under the persisted key; otherwise a clean session
    /// boundary (re-handshake) is established before any further write.
    private func restoreHold(_ stored: RideIntent, device: BleDevice) async {
        setState(.reconnecting)
        // Rebind the observation store to the persisted ride identity (telemetry flows again).
        await observation.reset(rideID: stored.rideID)
        do {
            _ = try await enqueue("restore held ride", .high) {
                try await self.runSequenceOnDevice(
                    device,
                    mode: stored.mode,
                    label: "restore ride",
                    commands: openSteps,
                    expectedWheel: 0,
                    hold: true,
                    rideID: stored.rideID,
                    startedAt: stored.startedAt,
                    continuityKey: stored.sessionKey
                )
            }
            lastRenewalAt = epochMs()
            armKeepAlive()
            log(.ok, "BLE: held ride restored for \(stored.deviceName)")
        } catch {
            // A connectivity failure does not erase an unresolved ride: keep the durable
            // holding intent and retry the reconciliation at the next legitimate opportunity.
            log(.error, "BLE: could not restore the held ride (\(error.localizedDescription)) — intent preserved, will retry")
            restoreUnresolved = true
            setState(.idle)
        }
    }

    /// A restoration that failed on connectivity — retried on foreground transitions.
    private var restoreUnresolved = false

    private func clearRideFacts() async {
        let revision = intent?.revision
        intent = nil
        heldDevice = nil
        heldMode = nil
        do {
            try await intentStore.clear(ifRevision: revision)
        } catch {
            log(.error, "BLE: durable intent clear failed (\(error.localizedDescription))")
        }
        await observation.clear()
        publish()
    }

    // MARK: public use cases

    func setAppActive(_ active: Bool) {
        guard appActive != active else { return }
        appActive = active
        if !active {
            activeSequenceReader?.abort("app backgrounded")
            telemetryTask?.cancel()
            telemetryTask = nil
            log(.info, "BLE: telemetry paused while app is backgrounded")
            // Background contract: idle/scanning releases scan work.
            if state == .scanning {
                ble.stopScanNow()
            }
            return
        }
        if heldDevice != nil, !stopFenced, telemetryTask == nil {
            startTelemetryLoop()
            log(.info, "BLE: telemetry resumed on foreground")
        }
        // Legitimate execution opportunity: evaluate how long the lock has been silent,
        // and retry any unresolved restoration.
        evaluateIdleGap("foreground")
        if restoreUnresolved, let current = intent {
            restoreUnresolved = false
            let device = BleDevice(id: current.deviceId, name: current.deviceName, rssi: nil)
            Task {
                await self.resumeIntent(current, device: device)
            }
        }
    }

    func nudgeKeepAlive(_ reason: String) {
        scheduleRenewal(reason)
    }

    func scanNearby(onUpdate: (@Sendable ([BleDevice]) -> Void)?) async -> [BleDevice] {
        if state == .idle {
            setState(.scanning)
        }
        let devices = await ble.scanForYcLocks(timeoutMs: options.scanTimeoutMs, onUpdate: onUpdate)
        if state == .scanning {
            setState(.idle)
        }
        return devices
    }

    func stopScan() {
        ble.stopScanNow()
        if state == .scanning {
            setState(.idle)
        }
    }

    /// No `ble_id` or server round-trip. The nonce comes from the advertised MAC.
    /// Actuation stays inhibited while durable state is unknown (unread journal).
    func startRide(device input: BleDevice?, mode: CryptoMode) async throws -> UnlockResult {
        guard !durableStateUnknown else {
            throw RideEngineError.stepFailed("Ride state could not be read — unlock is disabled until it is recovered.")
        }
        var device = input
        if device == nil {
            let locks = await scanNearby(onUpdate: nil)
            device = locks.first
        }
        guard let device else {
            throw BleClientError.notFound("No Dogasur found nearby", heard: 0)
        }
        log(.info, "BLE: unlock nearby \(describeDevice(device)) mode=\(mode.rawValue) hold=true — will keep the link open after success")

        let sameBike = heldDevice?.id == device.id
        let rideID = sameBike && intent != nil ? intent!.rideID : UUID()
        let startedAt = sameBike && intent != nil ? intent!.startedAt : epochMs()
        let baseRevision = sameBike && intent != nil ? intent!.revision : 0
        if heldDevice != nil {
            if !sameBike {
                log(.warn, "BLE: a ride is already held on \(describeDevice(heldDevice!)), dropping it before unlock")
            }
            await abandonHeldRide(keepFacts: sameBike)
        }
        if !sameBike {
            // A new ride starts a new observation: no field may leak across rides.
            await observation.reset(rideID: rideID)
        }
        let result = try await performStart(device: device, mode: mode, rideID: rideID, startedAt: startedAt, baseRevision: baseRevision)
        lastRenewalAt = epochMs()
        armKeepAlive()
        log(.ok, "BLE: unlock held \(describeDevice(device)) — keep-alive armed")
        return result
    }

    /// The committed start: the `.starting` intent is persisted BEFORE the first
    /// connection attempt, so a relaunch mid-sequence continues the committed operation.
    private func performStart(device: BleDevice, mode: CryptoMode, rideID: UUID, startedAt: Int64, baseRevision: Int = 0) async throws -> UnlockResult {
        let starting = RideIntent(
            rideID: rideID,
            revision: baseRevision + 1,
            phase: .starting,
            deviceId: device.id,
            deviceName: device.name ?? "Dogasur",
            mode: mode,
            startedAt: startedAt,
            sessionKey: nil,
            pendingActuation: nil,
            updatedAt: epochMs()
        )
        try await commitIntentDurable(starting)
        heldDevice = device
        heldMode = mode
        return try await enqueue("unlock nearby", .high) {
            try await self.runSequenceOnDevice(
                device,
                mode: mode,
                label: "unlock",
                commands: openSteps,
                expectedWheel: 0,
                hold: true,
                rideID: rideID,
                startedAt: startedAt,
                continuityKey: nil
            )
        }
    }

    /// Stops the held ride. Duplicate STOPs join the one in-flight operation.
    func stopRide() async throws {
        if let stopTask {
            try await stopTask.value
            return
        }
        guard intent != nil || link != nil else {
            throw RideEngineError.noRideToStop
        }
        let task: Task<Void, any Error> = Task { try await self.finishStop() }
        stopTask = task
        defer { stopTask = nil }
        try await task.value
    }

    /// Ends the ride held on this phone (admin remote end). A failed physical stop keeps
    /// the `.stopping` fence — it is NOT confused with a confirmed backend closure.
    func endHeldRide() async throws {
        if intent == nil && link == nil { return }
        try await stopRide()
    }

    /// Drops the ride held on this phone without sending a BLE lock command (server-only end).
    func dropHeldRide() async {
        await abandonHeldRide(keepFacts: false)
    }

    /// Unlocks one bike and disconnects immediately (admin Fleet sweep). No keep-alive, so
    /// the bike re-engages on its own idle timer.
    func fleetUnlock(device: BleDevice) async throws -> UnlockResult {
        if let heldDevice, device.id == heldDevice.id {
            throw BleClientError.dropped("This is your active ride. Use the Ride screen to control it.")
        }
        log(.info, "BLE: unlock once \(describeDevice(device)) — the link closes when the command lands")
        return try await enqueue("fleet unlock \(device.name ?? device.id)", .low) {
            try await self.refreshHeldBeforeForeignOp("fleet unlock")
            return try await self.runSequenceOnDevice(
                device,
                mode: .working,
                label: "unlock once",
                commands: openSteps,
                expectedWheel: 0,
                hold: false,
                rideID: nil,
                startedAt: nil,
                continuityKey: nil,
                stampKind: .fleet,
                yieldToPriority: { await self.drainHigherThan(.low) }
            )
        }
    }

    func fleetLock(device: BleDevice) async throws -> UnlockResult {
        if let heldDevice, device.id == heldDevice.id {
            throw BleClientError.dropped("This is your active ride. Stop it from the Ride screen.")
        }
        log(.info, "BLE: lock once \(describeDevice(device)) — keeping any held ride intact")
        return try await enqueue("fleet lock \(device.name ?? device.id)", .low) {
            try await self.refreshHeldBeforeForeignOp("fleet lock")
            return try await self.runSequenceOnDevice(
                device,
                mode: .working,
                label: "lock once",
                commands: stopSteps,
                expectedWheel: 1,
                hold: false,
                rideID: nil,
                startedAt: nil,
                continuityKey: nil,
                stampKind: .fleet,
                yieldToPriority: { await self.drainHigherThan(.low) }
            )
        }
    }

    // MARK: - sequence engine

    private func runSequenceOnDevice(
        _ device: BleDevice,
        mode: CryptoMode,
        label: String,
        commands: [CommandStep],
        expectedWheel: Int?,
        hold: Bool,
        rideID: UUID?,
        startedAt: Int64?,
        continuityKey: [UInt8]?,
        stampKind: OpStamp.Kind = .start,
        yieldToPriority: (() async -> Void)? = nil
    ) async throws -> UnlockResult {
        let sequenceStamp = stamp(stampKind)
        var session = try YcSession(bleId: macForNonce(device), mode: mode, sessionKeyOverride: continuityKey)
        if continuityKey != nil {
            log(.cmd, "BLE: attempting validated session continuity with the persisted key")
        }
        log(.cmd, "BLE: nonce \(ByteEncoding.bytesToHex(session.getNonce()))")
        let reader = FrameReader(logger: options.logger)
        let started = epochMs()
        log(.info, "BLE: sequence \"\(label)\" \(describeDevice(device)) mode=\(mode.rawValue) hold=\(hold) expectedWheel=\(expectedWheel.map(describeWheel) ?? "none") commands=\(commands.map(\.label).joined(separator: " → "))")

        let holdCancelled = {
            hold && (self.stopFenced || (rideID != nil && rideID != self.intent?.rideID))
        }

        var unsubscribe: (@Sendable () -> Void)?
        var unwatch: (@Sendable () -> Void)?
        var connectionToken = 0
        var generation = 0
        var keep = false
        var thrown: (any Error)?
        activeSequenceReader = reader
        if hold {
            startRideSurfaces(device)
        }
        do {
            if holdCancelled() { throw RideEngineError.staleFence }
            if stampKind != .fleet { setState(.connecting) }
            connectionToken = try await ble.connect(device.id)
            if hold {
                linkEpochCounter += 1
                generation = linkEpochCounter
                let watchedEpoch = generation
                unwatch = ble.watchDisconnect(device.id) { [weak self] reason in
                    Task { await self?.noteLinkDropped(watchedEpoch, reason: reason) }
                }
                log(.info, "BLE: watching link epoch=\(generation) token=\(connectionToken)")
            }
            if stampKind != .fleet { setState(.discovering) }
            unsubscribe = try await ble.subscribe(device.id, serviceUuid: options.target.serviceUuid, characteristicUuid: options.readCharacteristicUuid) { [weak self] bytes in
                reader.push(bytes)
                if hold {
                    Task { await self?.noteActivity(bytes) }
                }
            }

            if let yieldToPriority { await yieldToPriority() }
            if holdCancelled() { throw RideEngineError.staleFence }

            // Let the CCCD notification-enable write complete before sending anything,
            // otherwise the lock's fast response can arrive before notifications are on.
            if options.notifySetupDelayMs > 0 {
                log(.info, "BLE: wait \(options.notifySetupDelayMs)ms for notify setup")
                try await Task.sleep(nanoseconds: UInt64(options.notifySetupDelayMs) * 1_000_000)
            }
            if holdCancelled() { throw RideEngineError.staleFence }

            let linkEpoch = generation
            if continuityKey != nil {
                // Validate the persisted session before trusting it: one status query under
                // the stored key. Any failure means a clean session boundary is required.
                if stampKind != .fleet { setState(.handshaking) }
                do {
                    _ = try await transact(device.id, frame: session.buildCommand(YC.getStatusData), reader: reader, session: session, stamp: sequenceStamp, linkEpoch: linkEpoch, timeoutMs: statusTimeoutMs)
                    log(.ok, "BLE: session continuity validated — skipping re-handshake")
                } catch {
                    log(.warn, "BLE: continuity invalid (\(error.localizedDescription)) — clean session boundary, re-handshaking")
                    let fresh = try YcSession(bleId: macForNonce(device), mode: mode)
                    _ = try await transact(device.id, frame: fresh.buildCommand(YC.sessionKeyData), reader: reader, session: fresh, stamp: sequenceStamp, linkEpoch: linkEpoch)
                    session = fresh
                    log(.ok, "BLE: session key agreed after boundary")
                }
            } else {
                if stampKind != .fleet { setState(.handshaking) }
                _ = try await transact(device.id, frame: session.buildCommand(YC.sessionKeyData), reader: reader, session: session, stamp: sequenceStamp, linkEpoch: linkEpoch)
                log(.ok, "BLE: session key agreed")
            }

            if let yieldToPriority { await yieldToPriority() }
            if holdCancelled() { throw RideEngineError.staleFence }

            if stampKind != .fleet { setState(.commanded) }
            try await runSteps(device.id, session: session, reader: reader, commands: commands, label: label, expectedWheel: expectedWheel, stamp: sequenceStamp, linkEpoch: linkEpoch, yieldToPriority: yieldToPriority)

            log(.ok, "BLE: \(label) complete in \(epochMs() - started)ms")
            keep = hold && !holdCancelled()
            log(.info, "BLE: sequence \"\(label)\" keep=\(keep) hold=\(hold) fenced=\(stopFenced) epoch=\(generation) token=\(connectionToken)")
        } catch {
            log(.error, "BLE: sequence \"\(label)\" failed after \(epochMs() - started)ms (\(error.localizedDescription))")
            thrown = error
        }

        // try/finally: the release (or hold) bookkeeping runs on success and failure alike.
        var keepEstablished = false
        if keep, thrown == nil, let rideID, let startedAt {
            do {
                // The durable `.holding` commit (with the session key) must be confirmed
                // BEFORE the link is treated as held; an unconfirmed commit releases it.
                try await commitIntentDurable(RideIntent(
                    rideID: rideID,
                    revision: (intent?.revision ?? 1) + 1,
                    phase: .holding,
                    deviceId: device.id,
                    deviceName: device.name ?? "Dogasur",
                    mode: mode,
                    startedAt: startedAt,
                    sessionKey: session.getSessionKey(),
                    pendingActuation: nil,
                    updatedAt: epochMs()
                ))
                keepEstablished = true
            } catch {
                thrown = error
            }
        }
        if keepEstablished, let unsubscribe, let unwatch, let rideID, let startedAt {
            if activeSequenceReader === reader { activeSequenceReader = nil }
            link = HeldLink(
                device: device,
                mode: mode,
                session: session,
                reader: reader,
                unsubscribe: unsubscribe,
                unwatch: unwatch,
                epoch: generation,
                connectionToken: connectionToken
            )
            heldDevice = device
            heldMode = mode
            lastRenewalAt = epochMs()
            lastActivityAt = epochMs()
            if liveStatusStartedFor != device.id {
                liveStatusStartedFor = device.id
                liveStatus?.start(bikeName: device.name ?? "Dogasur", startedAt: startedAt, rideID: rideID)
            } else {
                liveStatus?.setState(.riding)
            }
            setState(.held)
            log(.ok, "BLE: holding \(describeDevice(device)) epoch=\(generation) token=\(connectionToken) — connection stays open")
        } else {
            if activeSequenceReader === reader { activeSequenceReader = nil }
            log(.info, "BLE: releasing \(describeDevice(device)) after \"\(label)\" keep=\(keep) subscribed=\(unsubscribe != nil) watched=\(unwatch != nil) token=\(connectionToken)")
            if hold {
                stopRideSurfaces()
            }
            unwatch?()
            unsubscribe?()
            if connectionToken > 0 {
                await ble.disconnect(device.id, connectionToken: connectionToken)
            }
            if !hold, stampKind != .fleet, state == .commanded || state == .connecting || state == .discovering || state == .handshaking {
                setState(intent == nil ? .idle : .held)
            }
        }
        if let thrown { throw thrown }
        return UnlockResult(deviceId: device.id, deviceName: device.name)
    }

    /// "OK" and "IS" both mean the end state was reached. The wheel byte on a status
    /// response is the physical truth, not the command's ack. Mutating commands are
    /// journaled (possible-actuation) before dispatch.
    private func runSteps(
        _ deviceId: String,
        session: YcSession,
        reader: FrameReader,
        commands: [CommandStep],
        label: String,
        expectedWheel: Int?,
        stamp: OpStamp,
        linkEpoch: Int,
        timeoutMs: Int64? = nil,
        yieldToPriority: (() async -> Void)? = nil
    ) async throws {
        var lastWheel: Int?
        for (index, step) in commands.enumerated() {
            if let yieldToPriority { await yieldToPriority() }
            if index == commands.count - 1 {
                // Verification evidence is tracked per command boundary: anything the lock
                // reported BEFORE the final command is pre-command evidence and never
                // counts toward completion.
                lastWheel = nil
            }
            log(.info, "BLE: send \(step.label)")
            if step.mutating {
                try await journalActuation(step)
            }
            let response = try await transact(deviceId, frame: session.buildCommand(step.command), reader: reader, session: session, stamp: stamp, linkEpoch: linkEpoch, timeoutMs: timeoutMs)
            if let wheel = response.wheel { lastWheel = wheel }
            if let statusCode = response.statusCode {
                if controlSuccessStatuses.contains(statusCode) {
                    log(.ok, "BLE: \(step.label) acknowledged (\(statusCode))")
                } else {
                    throw RideEngineError.stepFailed("BLE: \(step.label) failed (status=\(statusCode), packetType=0x\(String(response.packetType, radix: 16)))")
                }
            } else {
                let stateText = response.ignition != nil || response.wheel != nil
                    ? " ignition=\(describeOnOff(response.ignition)) wheel=\(describeWheel(response.wheel))"
                    : ""
                log(.ok, "BLE: \(step.label) ok (packetType=0x\(String(response.packetType, radix: 16))\(stateText))")
            }
        }
        if let expectedWheel {
            if lastWheel != expectedWheel {
                lastWheel = try await pollWheelUntilSettled(deviceId, session: session, reader: reader, expectedWheel: expectedWheel, label: label, lastWheel: lastWheel, stamp: stamp, linkEpoch: linkEpoch, yieldToPriority: yieldToPriority)
            }
            log(.ok, "BLE: \(label) verified wheel=\(describeWheel(expectedWheel))")
        }
        // The possible-actuation journal clears only after physical-state verification.
        try await clearActuationJournal()
    }

    /// Journals a possible actuation BEFORE dispatch — awaited, and a journal that cannot
    /// be durably confirmed inhibits the write by throwing.
    private func journalActuation(_ step: CommandStep) async throws {
        guard let current = intent else { return }
        try await commitIntentDurable(current.with(phase: current.phase, pendingActuation: ByteEncoding.bytesToHex(step.command)))
    }

    private func clearActuationJournal() async throws {
        guard let current = intent, current.pendingActuation != nil else { return }
        try await commitIntentDurable(current.with(phase: current.phase, pendingActuation: nil))
    }

    /// Polls IGS until the wheel byte reaches `expectedWheel` or the settle window closes.
    private func pollWheelUntilSettled(
        _ deviceId: String,
        session: YcSession,
        reader: FrameReader,
        expectedWheel: Int,
        label: String,
        lastWheel: Int?,
        stamp: OpStamp,
        linkEpoch: Int,
        yieldToPriority: (() async -> Void)? = nil
    ) async throws -> Int {
        let deadline = epochMs() + settleVerifyMs
        var wheel = lastWheel
        log(.info, "BLE: \(label) waiting for wheel=\(describeWheel(expectedWheel)) (currently \(describeWheel(wheel))) — polling IGS")
        while epochMs() < deadline {
            try await Task.sleep(nanoseconds: UInt64(settlePollMs) * 1_000_000)
            if let yieldToPriority { await yieldToPriority() }
            let response = try await transact(deviceId, frame: session.buildCommand(YC.getStatusData), reader: reader, session: session, stamp: stamp, linkEpoch: linkEpoch, timeoutMs: statusTimeoutMs)
            if let value = response.wheel { wheel = value }
            if wheel == expectedWheel {
                log(.ok, "BLE: \(label) wheel settled at \(describeWheel(expectedWheel))")
                return expectedWheel
            }
        }
        log(.error, "BLE: \(label) verify failed — wheel=\(describeWheel(wheel)), expected \(describeWheel(expectedWheel)) after \(settleVerifyMs)ms")
        throw RideEngineError.verifyFailed
    }

    /// One outstanding application command per link: the expected reply is installed in the
    /// reader BEFORE the write is submitted; ATT completion (write deadline) and the
    /// application-reply deadline are separate; intent is re-checked before the write.
    private func transact(
        _ deviceId: String,
        frame: [UInt8],
        reader: FrameReader,
        session: YcSession,
        stamp: OpStamp,
        linkEpoch: Int,
        timeoutMs: Int64? = nil
    ) async throws -> YcResponse {
        // Classify unsolicited frames queued before this write once, then discard them —
        // the response we read must be the one for THIS command.
        let discarded = reader.flush()
        if discarded.frames > 0 || discarded.bytes > 0 {
            log(.warn, "BLE: flushed \(discarded.frames) stale frame(s) and \(discarded.bytes) buffered byte(s) before write to \(deviceId)")
        }
        for stale in discarded.droppedFrames {
            if let parsed = try? session.parseResponse(stale), let telemetry = parsed.telemetry {
                ingestSample(telemetry, deviceId: deviceId, linkEpoch: linkEpoch)
            }
        }
        // Intent is re-checked immediately before the physical write.
        guard fenceAllows(stamp) else { throw RideEngineError.staleFence }
        let started = epochMs()
        let timeout = timeoutMs ?? options.responseTimeoutMs
        log(.cmd, "BLE: transact \(deviceId) write \(frame.count) bytes, wait up to \(timeout)ms op=\(stamp.operationID.uuidString.prefix(8))")
        // Install the expected reply before submitting the write.
        async let reply = reader.nextFrame(timeoutMs: timeout)
        do {
            try await ble.write(deviceId, target: options.target, bytes: frame, writeType: options.writeType)
        } catch {
            reader.abort("write failed")
            throw error
        }
        let responseFrame: [UInt8]
        do {
            responseFrame = try await reply
        } catch {
            // Expired ambiguous command: the write may have landed. The stream is poisoned —
            // a clean session boundary plus status query is required before any further write.
            log(.error, "BLE: ambiguous command expired on \(deviceId) (\(error.localizedDescription)) — stream poisoned")
            throw RideEngineError.poisoned
        }
        let parsed = try session.parseResponse(responseFrame)
        log(.ok, "BLE: transact \(deviceId) response \(responseFrame.count) bytes in \(epochMs() - started)ms \(describe(parsed))")
        if let telemetry = parsed.telemetry {
            ingestSample(telemetry, deviceId: deviceId, linkEpoch: linkEpoch)
        }
        return parsed
    }

    private func ingestSample(_ telemetry: VehicleTelemetry, deviceId: String, linkEpoch: Int) {
        guard let intent else { return }
        let isForeignBike = heldDevice != nil && deviceId != heldDevice!.id
        guard !isForeignBike, linkEpoch == link?.epoch ?? linkEpoch else { return }
        // Recover-on-drift evaluates only current-epoch evidence from THIS report.
        if keeper.drift(telemetry), !stopFenced {
            driftPending = true
        }
        Task { await observation.ingest(rideID: intent.rideID, linkEpoch: linkEpoch, packet: telemetry) }
    }

    private func describe(_ response: YcResponse) -> String {
        "packetType=0x\(String(response.packetType, radix: 16)) status=\(response.statusCode ?? "-") ignition=\(describeOnOff(response.ignition)) wheel=\(describeWheel(response.wheel)) sessionKeyUpdated=\(response.isSessionResponse)"
    }

    // MARK: - bike-driven keep-alive loop (wake path)

    /// Every inbound notification on the held link, processed on the engine executor inside
    /// the bluetooth-central wake window: validate epoch+intent, then submit the renewal
    /// write here — no UI hop, no HTTP, no file flush, no phone timer on this path.
    private func noteActivity(_ bytes: [UInt8]) {
        _ = bytes
        lastActivityAt = epochMs()
        guard link != nil, !stopFenced, intent?.phase == .holding else { return }
        if driftPending {
            scheduleRenewal("drift")
        } else if keeper.pulseDue(lastPulseAt: lastRenewalAt, now: lastActivityAt) {
            scheduleRenewal("notification")
        }
    }

    private func startTelemetryLoop() {
        telemetryTask?.cancel()
        guard appActive else { return }
        telemetryTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(RideKeeper.standard.telemetryMs) * 1_000_000)
                guard !Task.isCancelled else { return }
                await self?.scheduleTelemetry("interval")
            }
        }
    }

    private func armKeepAlive() {
        disarmKeepAlive()
        log(.ok, "BLE: keep-alive armed (notification-driven, cadence \(keeper.keepAliveMs)ms), telemetry every \(keeper.telemetryMs)ms\(heldDevice.map { " for \(describeDevice($0))" } ?? "") epoch=\(link?.epoch.description ?? "none") token=\(link?.connectionToken.description ?? "none")")
        if appActive {
            startTelemetryLoop()
        }
    }

    private func disarmKeepAlive() {
        telemetryTask?.cancel()
        telemetryTask = nil
    }

    private func scheduleRenewal(_ reason: String) {
        guard !stopFenced, intent?.phase == .holding, heldDevice != nil else {
            log(.info, "BLE: skip keep-alive (\(reason)) fenced=\(stopFenced) held=\(heldDevice.map(describeDevice) ?? "none")")
            return
        }
        guard !renewalPending else {
            log(.info, "BLE: skip keep-alive (\(reason)) — a renewal is already queued")
            return
        }
        renewalPending = true
        // Same serial executor: this Task inherits the engine actor.
        Task {
            defer { renewalPending = false }
            do {
                try await enqueue("keep-alive (\(reason))", .normal) {
                    try await self.pulseKeepAlive(reason)
                }
            } catch {
                log(.warn, "BLE: keep-alive (\(reason)) ended (\(error.localizedDescription)) — the next notification will retry")
            }
        }
    }

    private func pulseKeepAlive(_ reason: String) async throws {
        guard !stopFenced, let currentIntent = intent, currentIntent.phase == .holding else {
            log(.info, "BLE: keep-alive pulse (\(reason)) no-op fenced=\(stopFenced)")
            return
        }
        guard let link else {
            log(.warn, "BLE: keep-alive pulse (\(reason)) has no link — reconnecting")
            try await recoverHeldLink(reason, staleEpoch: nil)
            return
        }
        let pulseStamp = stamp(.renewal)
        log(.info, "BLE: keep-alive pulse (\(reason)) \(describeDevice(link.device)) epoch=\(link.epoch) token=\(link.connectionToken)")
        activeBackgroundOp = true
        defer { activeBackgroundOp = false }
        do {
            try await applyOnLink(link, commands: keepAliveSteps, label: "keep-alive", stamp: pulseStamp)
            if driftPending {
                // Recover-on-drift, same authorized unexpired holding ride, current-epoch
                // evidence, no stop fence: verify unlocked+on after CI1 → CW0.
                let status = try await transact(link.device.id, frame: link.session.buildCommand(YC.getStatusData), reader: link.reader, session: link.session, stamp: stamp(.renewal), linkEpoch: link.epoch, timeoutMs: statusTimeoutMs)
                let powered = status.ignition == 1 || status.telemetry?.ignitionOn == true
                let unlocked = status.wheel == 0 || status.telemetry?.wheelLocked == false
                if powered && unlocked {
                    driftPending = false
                    consecutiveDriftFailures = 0
                    log(.ok, "BLE: drift corrected — ignition=on wheel=unlocked")
                } else {
                    consecutiveDriftFailures += 1
                    log(.warn, "BLE: drift persists after pulse (\(consecutiveDriftFailures)/\(keeper.driftEscalateAfter)) ignition=\(describeOnOff(status.ignition)) wheel=\(describeWheel(status.wheel))")
                    if consecutiveDriftFailures >= keeper.driftEscalateAfter {
                        driftPending = false
                        consecutiveDriftFailures = 0
                        // Repeated drift is an actionable failure: reconnect and let the
                        // recovery path surface it.
                        throw BleClientError.dropped("drift did not correct after \(keeper.driftEscalateAfter) pulses")
                    }
                }
            }
            lastRenewalAt = epochMs()
            lastActivityAt = epochMs()
            log(.ok, "BLE: keep-alive pulse (\(reason)) acknowledged epoch=\(link.epoch)")
        } catch {
            if stopFenced || currentIntent.rideID != intent?.rideID {
                log(.info, "BLE: keep-alive pulse (\(reason)) failed during stop, not reconnecting (\(error.localizedDescription))")
                return
            }
            log(.warn, "BLE: keep-alive pulse (\(reason)) failed (\(error.localizedDescription)) — reconnecting")
            try await recoverHeldLink(reason, staleEpoch: link.epoch)
        }
    }

    private func scheduleTelemetry(_ reason: String) {
        guard !stopFenced, heldDevice != nil, !telemetryPending else { return }
        telemetryPending = true
        Task {
            defer { telemetryPending = false }
            do {
                try await enqueue("telemetry (\(reason))", .low) {
                    try await self.pulseTelemetry()
                }
            } catch {
                // Best-effort: a failed read never closes the ride — keep-alive recovers the link.
                log(.warn, "BLE: telemetry (\(reason)) read failed (\(error.localizedDescription))")
            }
        }
    }

    private func pulseTelemetry() async throws {
        guard let link, !stopFenced else { return }
        activeBackgroundOp = true
        defer { activeBackgroundOp = false }
        try await applyOnLink(link, commands: [igs], label: "telemetry", stamp: stamp(.status), timeoutMs: statusTimeoutMs)
    }

    private func applyOnLink(_ link: HeldLink, commands: [CommandStep], label: String, stamp: OpStamp, expectedWheel: Int? = nil, timeoutMs: Int64? = nil) async throws {
        try await runSteps(link.device.id, session: link.session, reader: link.reader, commands: commands, label: label, expectedWheel: expectedWheel, stamp: stamp, linkEpoch: link.epoch, timeoutMs: timeoutMs)
    }

    // MARK: - reconnect

    /// Idle-gap evaluation, called only at legitimate execution opportunities (foreground
    /// transitions, callback wakes) — never by a suspended watchdog.
    private func evaluateIdleGap(_ reason: String) {
        guard heldDevice != nil, !stopFenced, !recoveryPending else { return }
        let now = epochMs()
        guard keeper.idleGapExceeded(lastActivityAt: lastActivityAt, now: now) else { return }
        log(.warn, "BLE: idle gap \(now - lastActivityAt)ms with no notifications (\(reason)) — reconnecting")
        beginRecover("idle gap (\(reason))", staleEpoch: link?.epoch)
    }

    private func beginRecover(_ reason: String, staleEpoch: Int?) {
        guard !recoveryPending else { return }
        recoveryPending = true
        setState(.reconnecting)
        Task {
            defer { recoveryPending = false }
            do {
                try await enqueue("reconnect (\(reason))", .normal) {
                    try await self.recoverHeldLink(reason, staleEpoch: staleEpoch)
                }
            } catch {
                log(.warn, "BLE: reconnect (\(reason)) ended (\(error.localizedDescription))")
            }
        }
    }

    private func noteLinkDropped(_ epoch: Int, reason: String) {
        if stopFenced {
            log(.info, "BLE: link drop ignored during stop epoch=\(epoch) (\(reason))")
            return
        }
        guard let link, link.epoch == epoch else {
            log(.info, "BLE: link drop ignored epoch=\(epoch) live=\(link?.epoch.description ?? "none") (\(reason))")
            return
        }
        liveStatus?.setState(.reconnecting)
        log(.warn, "BLE: held link dropped epoch=\(epoch) (\(reason)) — queueing reconnect")
        beginRecover(reason, staleEpoch: epoch)
    }

    /// `staleEpoch` is the link that failed. A newer held link is left alone.
    private func recoverHeldLink(_ reason: String, staleEpoch: Int?) async throws {
        if let link, let staleEpoch, link.epoch != staleEpoch {
            log(.info, "BLE: skip reconnect (\(reason)) — epoch \(staleEpoch) is stale, live epoch=\(link.epoch)")
            return
        }
        if staleEpoch == nil, link != nil {
            log(.info, "BLE: skip reconnect (\(reason)) — epoch=\(link!.epoch) is already open")
            return
        }
        guard !stopFenced, let currentIntent = intent, currentIntent.phase == .holding, let device = heldDevice, let mode = heldMode else {
            log(.info, "BLE: skip reconnect (\(reason)) fenced=\(stopFenced) held=\(heldDevice.map(describeDevice) ?? "none")")
            return
        }
        let dead = link
        link = nil
        publish()
        log(.warn, "BLE: reconnect (\(reason)) \(describeDevice(device)) dropping epoch=\(dead?.epoch.description ?? "none")")
        let wasBackgroundOp = activeBackgroundOp
        activeBackgroundOp = true
        defer { activeBackgroundOp = wasBackgroundOp }
        if let dead {
            await releaseLink(dead, reason: reason)
        }
        guard !stopFenced, intent?.rideID == currentIntent.rideID, heldDevice != nil else {
            log(.info, "BLE: reconnect (\(reason)) aborted after release — stop won the race")
            return
        }
        // A lock whose phone-side link died keeps believing it is in-session until its
        // supervision timeout fires. The pending connection request stays queued while
        // suspended and is evaluated on the callbacks that wake the app.
        let deadline = epochMs() + keeper.recoverWindowMs
        var attempt = 0
        while true {
            guard !stopFenced, intent?.rideID == currentIntent.rideID, heldDevice != nil else { return }
            attempt += 1
            do {
                _ = try await runSequenceOnDevice(
                    device,
                    mode: mode,
                    label: "keep-alive",
                    commands: openSteps,
                    expectedWheel: 0,
                    hold: true,
                    rideID: currentIntent.rideID,
                    startedAt: currentIntent.startedAt,
                    continuityKey: nil,
                    stampKind: .repair
                )
                liveStatus?.setState(.riding)
                log(.ok, "BLE: reconnect (\(reason)) finished on attempt \(attempt)")
                return
            } catch {
                if stopFenced || intent?.rideID != currentIntent.rideID || epochMs() >= deadline {
                    log(.error, "BLE: reconnect (\(reason)) gave up after \(attempt) attempt\(attempt == 1 ? "" : "s") (\(error.localizedDescription))")
                    throw error
                }
                log(.warn, "BLE: reconnect (\(reason)) attempt \(attempt) failed (\(error.localizedDescription)) — retrying in \(keeper.recoverRetryMs)ms (zombie-link window)")
                await sleepAbortable(keeper.recoverRetryMs)
                guard !stopFenced, intent?.rideID == currentIntent.rideID, heldDevice != nil else {
                    log(.info, "BLE: reconnect (\(reason)) aborted after sleep — stop won the race")
                    return
                }
            }
        }
    }

    // MARK: - stop / abandon

    private func interruptBackgroundForStop(_ reason: String) {
        let wake = recoverSleepWake
        recoverSleepWake = nil
        wake?()
        if activeBackgroundOp {
            link?.reader.abort(reason)
            activeSequenceReader?.abort(reason)
        }
    }

    private func sleepAbortable(_ ms: Int64) async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            var resumed = false
            let resume = {
                guard !resumed else { return }
                resumed = true
                continuation.resume()
            }
            recoverSleepWake = resume
            Task {
                try? await Task.sleep(nanoseconds: UInt64(ms) * 1_000_000)
                if self.recoverSleepWake != nil {
                    self.recoverSleepWake = nil
                    resume()
                }
            }
        }
    }

    /// The stop: latch the fence by committing the higher `.stopping` revision BEFORE any
    /// mutating write can be dispatched; cancel queued start/renewal/repair by intent
    /// re-check; a write already on the wire is drained or its epoch abandoned; no old
    /// completion may schedule CW0 (renewals only ever schedule from notification wakes).
    private func finishStop() async throws {
        guard let currentIntent = intent else {
            log(.error, "BLE: finish ride aborted — nothing is held")
            throw RideEngineError.noRideToStop
        }
        let device = BleDevice(id: currentIntent.deviceId, name: currentIntent.deviceName, rssi: heldDevice?.rssi ?? nil)
        let mode = currentIntent.mode
        // Fence first: the durable stopping revision lands before any mutating write.
        try await commitIntentDurable(currentIntent.with(phase: .stopping, revision: currentIntent.revision + 1))
        setState(.stopping)
        liveStatus?.setState(.stopping)
        disarmKeepAlive()
        interruptBackgroundForStop("stop ride requested")
        log(.info, "BLE: finish ride \(describeDevice(device)) epoch=\(link?.epoch.description ?? "none") token=\(link?.connectionToken.description ?? "none")")

        do {
            try await enqueue("stop ride", .high) {
                let heldLink = self.link
                self.link = nil
                if let heldLink {
                    self.log(.info, "BLE: stop on the open link epoch=\(heldLink.epoch) token=\(heldLink.connectionToken)")
                    do {
                        try await self.applyOnLink(heldLink, commands: stopSteps, label: "stop", stamp: self.stamp(.stop), expectedWheel: 1)
                        await self.releaseLink(heldLink, reason: "stop succeeded")
                        self.log(.ok, "BLE: stop succeeded on the open link \(describeDevice(device))")
                        return
                    } catch {
                        self.log(.warn, "BLE: stop on the open link failed (\(error.localizedDescription)) — trying a fresh connection")
                        await self.releaseLink(heldLink, reason: "stop failed on open link")
                    }
                } else {
                    self.log(.warn, "BLE: stop has no open link — connecting fresh")
                }
                _ = try await self.runSequenceOnDevice(
                    device,
                    mode: mode,
                    label: "stop",
                    commands: stopSteps,
                    expectedWheel: 1,
                    hold: false,
                    rideID: currentIntent.rideID,
                    startedAt: nil,
                    continuityKey: nil,
                    stampKind: .stop
                )
            }
            await closeOutRide()
        } catch {
            // A failed stop must NEVER re-open the ride (no CI1 + CW0). Retry the LOCK on a
            // fresh connection — power on first, then lock, then verify it is actually locked.
            log(.error, "BLE: stop failed (\(error.localizedDescription)) — retrying the lock (not re-opening)")
            do {
                _ = try await enqueue("retry lock after failed stop", .high) {
                    try await self.runSequenceOnDevice(
                        device,
                        mode: mode,
                        label: "retry lock",
                        commands: stopSteps,
                        expectedWheel: 1,
                        hold: false,
                        rideID: currentIntent.rideID,
                        startedAt: nil,
                        continuityKey: nil,
                        stampKind: .stop
                    )
                }
                await closeOutRide()
            } catch {
                // The final lock attempt failed: the lock state is UNCONFIRMED. The fence
                // stays latched — no return to `.holding`, no clearing of the actuation
                // journal, no keep-alive re-arm (nothing may schedule CW0 now). Retry-stop
                // remains available: the durable `.stopping` intent drives the next attempt.
                log(.error, "BLE: stop unconfirmed (\(error.localizedDescription)) — fence retained, tap Stop to retry")
                publish()
                throw error
            }
        }
    }

    private func closeOutRide() async {
        await clearRideFacts()
        setState(.closed)
        stopRideSurfaces()
        log(.info, "BLE: ride closed")
        setState(.idle)
    }

    /// Drops a held ride without sending CI0. Used when a new ride replaces it or on server-only end.
    /// `keepFacts` preserves intent + observation (unlock-again on the same bike).
    private func abandonHeldRide(keepFacts: Bool) async {
        log(.warn, "BLE: abandon held ride \(heldDevice.map(describeDevice) ?? "none")")
        disarmKeepAlive()
        interruptBackgroundForStop("abandon held ride")
        try? await enqueue("abandon held ride", .high) {
            let dead = self.link
            self.link = nil
            if let dead {
                await self.releaseLink(dead, reason: "abandoned")
            }
        }
        if !keepFacts {
            stopRideSurfaces()
            await clearRideFacts()
            setState(.idle)
        }
        publish()
    }

    private func releaseLink(_ link: HeldLink, reason: String) async {
        log(.info, "BLE: release \(describeDevice(link.device)) epoch=\(link.epoch) token=\(link.connectionToken) reason=\(reason)")
        link.unwatch()
        link.unsubscribe()
        await ble.disconnect(link.device.id, connectionToken: link.connectionToken)
    }

    private func refreshHeldBeforeForeignOp(_ reason: String) async throws {
        if stopFenced || link == nil || epochMs() - lastRenewalAt < keeper.keepAliveMs / 2 {
            return
        }
        do {
            try await pulseKeepAlive("pre-\(reason)")
        } catch {
            log(.warn, "BLE: pre-\(reason) keep-alive failed (\(error.localizedDescription))")
        }
    }

    // MARK: - ride surfaces

    /// The system surfaces start at sequence begin, not after it succeeds.
    private func startRideSurfaces(_ device: BleDevice?) {
        if let rideID = intent?.rideID {
            liveStatus?.start(bikeName: device?.name ?? "Dogasur", startedAt: intent?.startedAt ?? epochMs(), rideID: rideID)
        }
        liveStatusStartedFor = device?.id
    }

    private func stopRideSurfaces() {
        liveStatus?.stop()
        liveStatusStartedFor = nil
    }
}
