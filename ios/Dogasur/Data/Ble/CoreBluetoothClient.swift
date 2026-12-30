@preconcurrency import CoreBluetooth
import Foundation

enum BleClientError: Error, Equatable {
    case notReady(BleReadiness)
    case notFound(String, heard: Int)
    case notConnected(String)
    case timeout(String, ms: Int64)
    case dropped(String)
}

/// Concrete BLE client backed by CoreBluetooth — the only type that touches CBCentralManager.
///
/// Background keep-alive: the central is created with `bluetooth-central` background mode
/// support and a state-restoration identifier, so iOS relaunches the app when the held
/// peripheral notifies or disconnects while the app is suspended. All delegate traffic is
/// funnelled onto one serial queue; async API calls register one-shot continuations there.
final class CoreBluetoothClient: NSObject, BleClient, CBCentralManagerDelegate, CBPeripheralDelegate, @unchecked Sendable {
    private static let restoreIdentifier = "dogasur.central"
    /// How long a single BLE write, connect, or teardown may take before the link is treated as dead.
    private static let opTimeoutMs: Int64 = 5_000
    private static let connectTimeoutMs: Int64 = 10_000
    private static let discoveryTimeoutMs: Int64 = 10_000

    private let queue = DispatchQueue(label: "dogasur.ble", qos: .userInitiated)
    private let logger: Logger?
    private var central: CBCentralManager!
    private var readinessWaiters: [UUID: CheckedContinuation<BleReadiness, Never>] = [:]

    private struct Connection {
        let peripheral: CBPeripheral
        let token: Int
    }

    private var peripherals: [String: CBPeripheral] = [:]
    private var connections: [String: Connection] = [:]
    private var nextConnectionToken = 1
    private var connectWaiters: [String: (Result<Int, Error>) -> Void] = [:]
    private var discoveryWaiters: [String: (Result<Void, Error>) -> Void] = [:]
    private var notifyWaiters: [String: (Result<Void, Error>) -> Void] = [:]
    private var writeWaiters: [String: (Result<Void, Error>) -> Void] = [:]
    private var writeReadyWaiters: [String: [(Result<Void, Error>) -> Void]] = [:]
    private var disconnectWaiters: [String: [() -> Void]] = [:]
    private var notificationHandlers: [String: [String: @Sendable ([UInt8]) -> Void]] = [:]
    private var dropWatchers: [String: (String) -> Void] = [:]
    /// Serializes connect/teardown per device id so a reconnect never races a teardown.
    private var connectChains: [String: Task<Void, Never>] = [:]
    private var scanStop: (() -> Void)?
    private var scanning = false

    init(logger: Logger?) {
        self.logger = logger
        super.init()
        central = CBCentralManager(
            delegate: self,
            queue: queue,
            options: [CBCentralManagerOptionRestoreIdentifierKey: CoreBluetoothClient.restoreIdentifier]
        )
    }

    // MARK: - readiness

    func prepare() async -> BleReadiness {
        await withCheckedContinuation { continuation in
            queue.async {
                if let readiness = self.readiness(for: self.central.state) {
                    self.logger?.info("BLE: radio \(self.describe(self.central.state))")
                    continuation.resume(returning: readiness)
                } else {
                    let id = UUID()
                    self.readinessWaiters[id] = continuation
                }
            }
        }
    }

    private func readiness(for state: CBManagerState) -> BleReadiness? {
        switch state {
        case .poweredOn: return .ready
        case .unauthorized: return .denied
        case .poweredOff: return .off
        case .unsupported: return .unsupported
        default: return nil
        }
    }

    // MARK: - scanning

    private static let ycNamePattern = try! NSRegularExpression(pattern: "^YC[0-9A-F]{12}$", options: .caseInsensitive)

    private static func matchesYcLock(_ name: String?) -> Bool {
        guard let name else { return false }
        return ycNamePattern.firstMatch(in: name, range: NSRange(name.startIndex..., in: name)) != nil
    }

    func scanForYcLocks(timeoutMs: Int64, onUpdate: (@Sendable ([BleDevice]) -> Void)?) async -> [BleDevice] {
        logger?.info("BLE: scanning for nearby YC locks (timeout \(timeoutMs)ms)")
        return await withCheckedContinuation { continuation in
            queue.async {
                var found: [String: BleDevice] = [:]
                var strongest: [String: Int] = [:]
                var finished = false
                let snapshot: () -> [BleDevice] = {
                    found.values.sorted { ($0.rssi ?? -.max) > ($1.rssi ?? -.max) }
                }
                let finish: () -> Void = {
                    guard !finished else { return }
                    finished = true
                    self.stopScanOnQueue()
                    let sorted = snapshot()
                    self.logger?.info("BLE: found \(sorted.count) YC lock\(sorted.count == 1 ? "" : "s") nearby")
                    continuation.resume(returning: sorted)
                }
                // A scan can be cut short (e.g. the user tapped Unlock as soon as a device appeared).
                self.scanStop = finish
                self.startScan { peripheral, name, rssi, ad in
                    let localName = ad[CBAdvertisementDataLocalNameKey] as? String
                    guard CoreBluetoothClient.matchesYcLock(name) || CoreBluetoothClient.matchesYcLock(localName) else { return }
                    let id = peripheral.identifier.uuidString
                    let previous = found[id]
                    let prevRssi = strongest[id] ?? -.max
                    let resolvedName = name ?? localName ?? previous?.name
                    // iOS often sends the CoreBluetooth UUID first and the YC name in a later, weaker packet.
                    let nameArrived = previous?.name == nil && resolvedName != nil
                    if previous == nil {
                        self.logger?.info("BLE: saw YC lock \(self.describeAdvertisement(peripheral, name: resolvedName, rssi: rssi, ad: ad))")
                    }
                    if previous != nil && !nameArrived && rssi < prevRssi { return }
                    if rssi >= prevRssi || previous == nil { strongest[id] = rssi }
                    found[id] = BleDevice(id: id, name: resolvedName, rssi: rssi >= prevRssi ? rssi : previous?.rssi ?? rssi)
                    onUpdate?(snapshot())
                } onError: { message in
                    self.logger?.error("BLE: scan error \(message)")
                    finish()
                }
                self.after(ms: timeoutMs) { finish() }
            }
        }
    }

    func stopScanNow() {
        queue.async {
            self.scanStop?()
        }
    }

    func watchYcLocks(windowMs: Int64, onUpdate: @escaping @Sendable ([BleDevice]) -> Void) async throws -> BleScanWatch {
        let central = try await readyCentral()
        _ = central
        let box = WatchBox()
        return try await withCheckedThrowingContinuation { continuation in
            queue.async {
                var seen: [String: (name: String?, rssi: Int, at: Int64)] = [:]
                var stopped = false
                var setupDone = false
                let snapshot: () -> [BleDevice] = {
                    let cutoff = Self.nowMs() - windowMs
                    seen = seen.filter { $0.value.at >= cutoff }
                    return seen
                        .map { BleDevice(id: $0.key, name: $0.value.name, rssi: $0.value.rssi) }
                        .sorted { $0.rssi ?? -.max > $1.rssi ?? -.max }
                }
                box.stop = { [weak self] in
                    guard let self else { return }
                    self.queue.async {
                        guard !stopped else { return }
                        stopped = true
                        self.stopScanOnQueue()
                        self.logger?.info("BLE: stopped watching nearby YC locks")
                    }
                }
                self.startScan { peripheral, name, rssi, ad in
                    guard !stopped else { return }
                    let localName = ad[CBAdvertisementDataLocalNameKey] as? String
                    guard CoreBluetoothClient.matchesYcLock(name) || CoreBluetoothClient.matchesYcLock(localName) else { return }
                    let id = peripheral.identifier.uuidString
                    let previous = seen[id]
                    let resolvedName = name ?? localName ?? previous?.name
                    let changed = previous == nil || previous?.name != resolvedName || abs((previous?.rssi ?? -200) - rssi) >= 5
                    seen[id] = (resolvedName, rssi, Self.nowMs())
                    if changed { onUpdate(snapshot()) }
                } onError: { message in
                    guard !stopped else { return }
                    stopped = true
                    self.logger?.error("BLE: scan error \(message)")
                    if !setupDone {
                        // Setup failed before the watch existed: settle the continuation once.
                        setupDone = true
                        continuation.resume(throwing: BleClientError.dropped(message))
                    } else {
                        // A radio failure during an established watch is a lifetime scan
                        // error — the caller's continuation is already settled, so the
                        // watch simply ends instead of resuming it a second time.
                        self.stopScanOnQueue()
                        onUpdate([])
                    }
                }
                // Prune quiet bikes from the window every 2s.
                let prune = DispatchSource.makeTimerSource(queue: self.queue)
                prune.schedule(deadline: .now() + 2, repeating: 2)
                prune.setEventHandler {
                    guard !stopped else { return }
                    onUpdate(snapshot())
                }
                prune.resume()
                box.prune = prune
                self.logger?.info("BLE: watching nearby YC locks, dropping any quiet for \(windowMs)ms")
                setupDone = true
                continuation.resume(returning: BleScanWatch { [box] in
                    box.prune?.cancel()
                    box.stop?()
                })
            }
        }
    }

    /// A watch's timer must be cancelled from any thread; the box hops threads safely.
    private final class WatchBox: @unchecked Sendable {
        var stop: (() -> Void)?
        var prune: DispatchSourceTimer?
    }

    private func startScan(
        onDevice: @escaping (CBPeripheral, String?, Int, [String: Any]) -> Void,
        onError: @escaping (String) -> Void
    ) {
        scanErrorHandler = onError
        scanDeviceHandler = onDevice
        scanning = true
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    private var scanDeviceHandler: ((CBPeripheral, String?, Int, [String: Any]) -> Void)?
    private var scanErrorHandler: ((String) -> Void)?

    private func stopScanOnQueue() {
        guard scanning else { return }
        scanning = false
        central.stopScan()
        scanDeviceHandler = nil
        scanErrorHandler = nil
        scanStop = nil
    }

    // MARK: - connect

    func connect(_ deviceId: String) async throws -> Int {
        try await enqueueConnect(deviceId) {
            try await self.connectOnce(deviceId)
        }
    }

    /// Runs `task` serialized against every other connect/teardown for the same device id.
    private func enqueueConnect<T>(_ deviceId: String, _ task: @escaping () async throws -> T) async throws -> T {
        let previous = connectChains[deviceId] ?? Task<Void, Never> {}
        let run = Task<T, Error> {
            _ = await previous.result
            return try await task()
        }
        connectChains[deviceId] = Task<Void, Never> {
            _ = await run.result
        }
        return try await run.value
    }

    private func connectOnce(_ deviceId: String) async throws -> Int {
        let started = Self.nowMs()
        guard let uuid = UUID(uuidString: deviceId) else {
            throw BleClientError.notFound(deviceId, heard: 0)
        }
        logger?.cmd("BLE: connect \(deviceId) timeout=\(CoreBluetoothClient.connectTimeoutMs)ms")
        // Android cannot scan and connect on the same radio; on iOS it is legal but wasteful.
        stopScanOnQueueInline()

        // Tear down any existing link to this device BEFORE connecting again: a stored
        // CBPeripheral wrapping the same hardware kills the new link if cancelled after.
        if let existing = connections[deviceId] {
            logger?.warn("BLE: replacing connection token=\(existing.token)")
            await tearDown(existing, reason: "replaced")
        }

        guard let peripheral = await peripheralOnQueue(uuid: uuid, deviceId: deviceId) else {
            throw BleClientError.notFound("\(deviceId) is not known to CoreBluetooth — rescan", heard: 0)
        }
        peripheral.delegate = self

        let token = try await withTimeout(Self.connectTimeoutMs, label: "BLE connect of \(deviceId)") { [weak self] in
            guard let self else { throw BleClientError.dropped("client released") }
            return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Int, Error>) in
                self.queue.async {
                    var resumed = false
                    let resume: (Result<Int, Error>) -> Void = { result in
                        guard !resumed else { return }
                        resumed = true
                        continuation.resume(with: result)
                    }
                    self.connectWaiters[deviceId] = resume
                    self.peripherals[deviceId] = peripheral
                    self.central.connect(peripheral, options: nil)
                }
            }
        } onTimeout: { [weak self] in
            guard let self else { return }
            self.queue.async {
                // Settle the operation's continuation with the timeout error — a waiter
                // must never be left suspended.
                let timeoutError = BleClientError.timeout("BLE connect of \(deviceId)", ms: CoreBluetoothClient.connectTimeoutMs)
                if let resume = self.connectWaiters.removeValue(forKey: deviceId) {
                    resume(.failure(timeoutError))
                }
                self.central.cancelPeripheralConnection(peripheral)
            }
        }

        // Connected. Discover the NUS service + both characteristics before handing out the token.
        do {
            try await discoverServices(peripheral: peripheral, deviceId: deviceId)
        } catch {
            await tearDown(Connection(peripheral: peripheral, token: token), reason: "discovery cleanup")
            throw error
        }
        await storeConnection(Connection(peripheral: peripheral, token: token), deviceId: deviceId)
        logger?.ok("BLE: connected token=\(token) in \(Self.nowMs() - started)ms")
        return token
    }

    private func stopScanOnQueueInline() {
        queue.async { self.stopScanOnQueue() }
    }

    private func peripheralOnQueue(uuid: UUID, deviceId: String) async -> CBPeripheral? {
        await withCheckedContinuation { continuation in
            queue.async {
                if let known = self.peripherals[deviceId] {
                    continuation.resume(returning: known)
                    return
                }
                let found = self.central.retrievePeripherals(withIdentifiers: [uuid]).first
                if let found {
                    self.peripherals[deviceId] = found
                    continuation.resume(returning: found)
                    return
                }
                // retrievePeripherals only knows peripherals this app has seen; a
                // zombie-session lock is still returned here after a prior connect.
                let connected = self.central.retrieveConnectedPeripherals(withServices: [])
                if let match = connected.first(where: { $0.identifier == uuid }) {
                    self.peripherals[deviceId] = match
                    continuation.resume(returning: match)
                } else {
                    continuation.resume(returning: nil)
                }
            }
        }
    }

    /// Queue-only. The token identifies one connection; older tokens must not disconnect it.
    private func nextToken() -> Int {
        nextConnectionToken += 1
        return nextConnectionToken
    }

    private func storeConnection(_ connection: Connection, deviceId: String) async {
        await withCheckedContinuation { continuation in
            queue.async {
                self.connections[deviceId] = connection
                continuation.resume()
            }
        }
    }

    private func discoverServices(peripheral: CBPeripheral, deviceId: String) async throws {
        try await withTimeout(CoreBluetoothClient.discoveryTimeoutMs, label: "BLE service discovery for \(deviceId)") { [weak self] in
            guard let self else { throw BleClientError.dropped("client released") }
            return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                self.queue.async {
                    var resumed = false
                    let resume: (Result<Void, Error>) -> Void = { result in
                        guard !resumed else { return }
                        resumed = true
                        continuation.resume(with: result)
                    }
                    self.discoveryWaiters[deviceId] = resume
                    peripheral.discoverServices(nil)
                }
            }
        } onTimeout: { [weak self] in
            self?.queue.async {
                let timeoutError = BleClientError.timeout("BLE service discovery for \(deviceId)", ms: CoreBluetoothClient.discoveryTimeoutMs)
                if let resume = self?.discoveryWaiters.removeValue(forKey: deviceId) {
                    resume(.failure(timeoutError))
                }
            }
        }
    }

    private func tearDown(_ connection: Connection, reason: String) async {
        await withCheckedContinuation { continuation in
            queue.async {
                let deviceId = connection.peripheral.identifier.uuidString
                self.logger?.info("BLE: teardown \(deviceId) token=\(connection.token) (\(reason))")
                self.connections.removeValue(forKey: deviceId)
                self.notificationHandlers.removeValue(forKey: deviceId)
                self.dropWatchers.removeValue(forKey: deviceId)
                self.writeWaiters.removeValue(forKey: deviceId)
                self.writeReadyWaiters.removeValue(forKey: deviceId)
                self.notifyWaiters.removeValue(forKey: deviceId)
                self.discoveryWaiters.removeValue(forKey: deviceId)
                self.connectWaiters.removeValue(forKey: deviceId)
                var resumed = false
                let done: () -> Void = {
                    guard !resumed else { return }
                    resumed = true
                    continuation.resume()
                }
                if self.disconnectWaiters[deviceId] != nil {
                    self.disconnectWaiters[deviceId]?.append(done)
                } else {
                    self.disconnectWaiters[deviceId] = [done]
                }
                self.central.cancelPeripheralConnection(connection.peripheral)
                // didDisconnectPeripheral always fires for a cancelled connection; the 5s
                // fallback covers stacks that never deliver it.
                self.after(ms: CoreBluetoothClient.opTimeoutMs) {
                    if !resumed {
                        self.logger?.warn("BLE: teardown of \(deviceId) did not answer — continuing")
                        done()
                    }
                }
            }
        }
    }

    // MARK: - subscribe / write / disconnect

    func subscribe(
        _ deviceId: String,
        serviceUuid: String,
        characteristicUuid: String,
        onData: @escaping @Sendable ([UInt8]) -> Void
    ) async throws -> @Sendable () -> Void {
        let connection = try requireConnection(deviceId)
        let characteristic = try requireCharacteristic(connection.peripheral, serviceUuid: serviceUuid, characteristicUuid: characteristicUuid, deviceId: deviceId)
        logger?.cmd("BLE: subscribe \(serviceUuid) / \(characteristicUuid) on \(deviceId)")
        if !characteristic.isNotifying {
            try await withTimeout(CoreBluetoothClient.opTimeoutMs, label: "BLE subscribe on \(deviceId)") { [weak self] in
                guard let self else { throw BleClientError.dropped("client released") }
                return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                    self.queue.async {
                        var resumed = false
                        let resume: (Result<Void, Error>) -> Void = { result in
                            guard !resumed else { return }
                            resumed = true
                            continuation.resume(with: result)
                        }
                        self.notifyWaiters[deviceId] = resume
                        connection.peripheral.setNotifyValue(true, for: characteristic)
                    }
                }
            } onTimeout: { [weak self] in
                self?.queue.async {
                    let timeoutError = BleClientError.timeout("BLE subscribe on \(deviceId)", ms: CoreBluetoothClient.opTimeoutMs)
                    if let resume = self?.notifyWaiters.removeValue(forKey: deviceId) {
                        resume(.failure(timeoutError))
                    }
                }
            }
        }
        queue.async {
            var handlers = self.notificationHandlers[deviceId] ?? [:]
            handlers[characteristicUuid.lowercased()] = onData
            self.notificationHandlers[deviceId] = handlers
            self.logger?.ok("BLE: subscribed (notifications enabled)")
        }
        return { [weak self] in
            guard let self else { return }
            self.queue.async {
                var handlers = self.notificationHandlers[deviceId] ?? [:]
                handlers.removeValue(forKey: characteristicUuid.lowercased())
                self.notificationHandlers[deviceId] = handlers
                if let characteristic = self.findCharacteristic(connection.peripheral, serviceUuid: serviceUuid, characteristicUuid: characteristicUuid), characteristic.isNotifying {
                    connection.peripheral.setNotifyValue(false, for: characteristic)
                }
            }
        }
    }

    func write(_ deviceId: String, target: BleWriteTarget, bytes: [UInt8], writeType: BleWriteType) async throws {
        let connection = try requireConnection(deviceId)
        let characteristic = try requireCharacteristic(connection.peripheral, serviceUuid: target.serviceUuid, characteristicUuid: target.characteristicUuid, deviceId: deviceId)
        let started = Self.nowMs()
        logger?.cmd("BLE: write \(deviceId) \(target.serviceUuid) / \(target.characteristicUuid) (\(writeType.rawValue)) \(bytes.count) bytes")
        logger?.cmd("BLE:   frame \(ByteEncoding.bytesToHex(bytes))")

        switch writeType {
        case .withoutResponse:
            try await waitForWriteReady(connection.peripheral, deviceId: deviceId)
            queue.async {
                connection.peripheral.writeValue(Data(bytes), for: characteristic, type: .withoutResponse)
            }
            logger?.ok("BLE: write queued in \(Self.nowMs() - started)ms")
        case .withResponse:
            try await withTimeout(CoreBluetoothClient.opTimeoutMs, label: "BLE write to \(deviceId)") { [weak self] in
                guard let self else { throw BleClientError.dropped("client released") }
                return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                    self.queue.async {
                        var resumed = false
                        let resume: (Result<Void, Error>) -> Void = { result in
                            guard !resumed else { return }
                            resumed = true
                            continuation.resume(with: result)
                        }
                        self.writeWaiters[deviceId] = resume
                        connection.peripheral.writeValue(Data(bytes), for: characteristic, type: .withResponse)
                    }
                }
            } onTimeout: { [weak self] in
                self?.queue.async {
                    let timeoutError = BleClientError.timeout("BLE write to \(deviceId)", ms: CoreBluetoothClient.opTimeoutMs)
                    if let resume = self?.writeWaiters.removeValue(forKey: deviceId) {
                        resume(.failure(timeoutError))
                    }
                }
            }
            logger?.ok("BLE: write acknowledged in \(Self.nowMs() - started)ms")
        }
    }

    /// `canSendWriteWithoutResponse` backpressure: wait for the ready callback before queueing more.
    private func waitForWriteReady(_ peripheral: CBPeripheral, deviceId: String) async throws {
        let ready = await withCheckedContinuation { continuation in
            queue.async {
                continuation.resume(returning: peripheral.canSendWriteWithoutResponse)
            }
        }
        guard !ready else { return }
        try await withTimeout(CoreBluetoothClient.opTimeoutMs, label: "BLE write-ready for \(deviceId)") { [weak self] in
            guard let self else { throw BleClientError.dropped("client released") }
            return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                self.queue.async {
                    var resumed = false
                    let resume: (Result<Void, Error>) -> Void = { result in
                        guard !resumed else { return }
                        resumed = true
                        continuation.resume(with: result)
                    }
                    var waiters = self.writeReadyWaiters[deviceId] ?? []
                    waiters.append(resume)
                    self.writeReadyWaiters[deviceId] = waiters
                }
            }
        } onTimeout: { [weak self] in
            self?.queue.async {
                let timeoutError = BleClientError.timeout("BLE write-ready for \(deviceId)", ms: CoreBluetoothClient.opTimeoutMs)
                let waiters = self?.writeReadyWaiters.removeValue(forKey: deviceId) ?? []
                for resume in waiters {
                    resume(.failure(timeoutError))
                }
            }
        }
    }

    func watchDisconnect(_ deviceId: String, onDrop: @escaping @Sendable (String) -> Void) -> @Sendable () -> Void {
        queue.async {
            var fired = false
            self.dropWatchers[deviceId] = { [logger = self.logger] reason in
                if fired {
                    logger?.info("BLE: extra disconnect signal ignored for \(deviceId) (\(reason))")
                    return
                }
                fired = true
                logger?.warn("BLE: disconnect signal for \(deviceId): \(reason)")
                onDrop(reason)
            }
            self.logger?.info("BLE: watching disconnect for \(deviceId)")
        }
        return { [weak self] in
            guard let self else { return }
            self.queue.async {
                self.dropWatchers.removeValue(forKey: deviceId)
                self.logger?.info("BLE: stopped watching disconnect for \(deviceId)")
            }
        }
    }

    func disconnect(_ deviceId: String, connectionToken: Int?) async {
        try? await enqueueConnect(deviceId) {
            await withCheckedContinuation { continuation in
                self.queue.async {
                    guard let connection = self.connections[deviceId] else {
                        self.logger?.info("BLE: skip disconnect \(deviceId) — no live connection")
                        continuation.resume()
                        return
                    }
                    if let connectionToken, connection.token != connectionToken {
                        self.logger?.info("BLE: skip disconnect \(deviceId) token=\(connectionToken) live=\(connection.token)")
                        continuation.resume()
                        return
                    }
                    self.logger?.info("BLE: disconnect \(deviceId) token=\(connection.token)")
                    Task {
                        await self.tearDown(connection, reason: "disconnect requested")
                        continuation.resume()
                    }
                }
            }
        }
    }

    // MARK: - lookup helpers

    private func requireConnection(_ deviceId: String) throws -> Connection {
        var result: Connection?
        queue.sync { result = connections[deviceId] }
        guard let connection = result else {
            throw BleClientError.notConnected("Device \(deviceId) is not connected")
        }
        return connection
    }

    private func findCharacteristic(_ peripheral: CBPeripheral, serviceUuid: String, characteristicUuid: String) -> CBCharacteristic? {
        guard let service = peripheral.services?.first(where: { $0.uuid.uuidString.lowercased() == serviceUuid.lowercased() }) else { return nil }
        return service.characteristics?.first(where: { $0.uuid.uuidString.lowercased() == characteristicUuid.lowercased() })
    }

    private func requireCharacteristic(_ peripheral: CBPeripheral, serviceUuid: String, characteristicUuid: String, deviceId: String) throws -> CBCharacteristic {
        guard let characteristic = findCharacteristic(peripheral, serviceUuid: serviceUuid, characteristicUuid: characteristicUuid) else {
            throw BleClientError.notConnected("Characteristic \(characteristicUuid) not found on \(deviceId)")
        }
        return characteristic
    }

    private func readyCentral() async throws -> CBCentralManager {
        let readiness = await prepare()
        guard readiness == .ready else {
            throw BleClientError.notReady(readiness)
        }
        return central
    }

    // MARK: - timeouts

    private func after(ms: Int64, _ work: @escaping () -> Void) {
        queue.asyncAfter(deadline: .now() + .milliseconds(Int(ms)), execute: work)
    }

    private func withTimeout<T>(
        _ ms: Int64,
        label: String,
        operation: @escaping () async throws -> T,
        onTimeout: @escaping () -> Void
    ) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask { try await operation() }
            group.addTask {
                try await Task.sleep(nanoseconds: UInt64(ms) * 1_000_000)
                onTimeout()
                throw BleClientError.timeout(label, ms: ms)
            }
            let result = try await group.next()!
            group.cancelAll()
            return result
        }
    }

    static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000)
    }

    // MARK: - logging helpers

    private func describe(_ state: CBManagerState) -> String {
        switch state {
        case .poweredOn: return "poweredOn"
        case .poweredOff: return "poweredOff"
        case .unauthorized: return "unauthorized"
        case .unsupported: return "unsupported"
        case .resetting: return "resetting"
        case .unknown: return "unknown"
        @unknown default: return "unknown"
        }
    }

    private func describeAdvertisement(_ peripheral: CBPeripheral, name: String?, rssi: Int, ad: [String: Any]) -> String {
        let localName = ad[CBAdvertisementDataLocalNameKey] as? String
        var mfg = "-"
        if let data = ad[CBAdvertisementDataManufacturerDataKey] as? Data {
            mfg = ByteEncoding.bytesToHex([UInt8](data))
        }
        return "name=\(name ?? "-") local=\(localName ?? "-") id=\(peripheral.identifier.uuidString) rssi=\(rssi) mfg=\(mfg)"
    }

    // MARK: - CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        let readiness = readiness(for: central.state)
        if central.state != .poweredOn {
            // The radio dropped: every waiter and watcher must hear it now, not at timeout.
            let reason = "Bluetooth radio \(describe(central.state))"
            if central.state == .poweredOff {
                failAll(reason)
            }
        }
        guard let readiness else { return }
        logger?.info("BLE: radio \(describe(central.state))")
        let waiters = readinessWaiters
        readinessWaiters.removeAll()
        for waiter in waiters.values {
            waiter.resume(returning: readiness)
        }
    }

    private func failAll(_ reason: String) {
        let connectW = connectWaiters; connectWaiters.removeAll()
        let discoveryW = discoveryWaiters; discoveryWaiters.removeAll()
        let notifyW = notifyWaiters; notifyWaiters.removeAll()
        let writeW = writeWaiters; writeWaiters.removeAll()
        let readyW = writeReadyWaiters; writeReadyWaiters.removeAll()
        for resume in connectW.values { resume(.failure(BleClientError.dropped(reason))) }
        for resume in discoveryW.values { resume(.failure(BleClientError.dropped(reason))) }
        for resume in notifyW.values { resume(.failure(BleClientError.dropped(reason))) }
        for resume in writeW.values { resume(.failure(BleClientError.dropped(reason))) }
        for resume in readyW.values.flatMap({ $0 }) { resume(.failure(BleClientError.dropped(reason))) }
        scanErrorHandler?(reason)
        let watchers = dropWatchers
        dropWatchers.removeAll()
        for watch in watchers.values { watch(reason) }
    }

    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
        for peripheral in restored {
            peripheral.delegate = self
            peripherals[peripheral.identifier.uuidString] = peripheral
            if peripheral.state == .connected {
                let token = nextToken()
                connections[peripheral.identifier.uuidString] = Connection(peripheral: peripheral, token: token)
                logger?.warn("BLE: restored live link \(peripheral.identifier.uuidString) token=\(token)")
            }
        }
        if !restored.isEmpty {
            logger?.info("BLE: state restoration returned \(restored.count) peripheral(s)")
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        peripherals[peripheral.identifier.uuidString] = peripheral
        let name = peripheral.name ?? advertisementData[CBAdvertisementDataLocalNameKey] as? String
        scanDeviceHandler?(peripheral, name, RSSI.intValue, advertisementData)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        let deviceId = peripheral.identifier.uuidString
        if let resume = connectWaiters.removeValue(forKey: deviceId) {
            let token = nextToken()
            connections[deviceId] = Connection(peripheral: peripheral, token: token)
            resume(.success(token))
        }
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        if let resume = connectWaiters.removeValue(forKey: deviceId) {
            resume(.failure(BleClientError.dropped("connect failed: \(error?.localizedDescription ?? "unknown")")))
        }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        let detail = error?.localizedDescription ?? "disconnected"
        let wasTracked = connections.removeValue(forKey: deviceId) != nil
        notificationHandlers.removeValue(forKey: deviceId)
        writeReadyWaiters.removeValue(forKey: deviceId)
        if let resume = notifyWaiters.removeValue(forKey: deviceId) { resume(.failure(BleClientError.dropped(detail))) }
        if let resume = writeWaiters.removeValue(forKey: deviceId) { resume(.failure(BleClientError.dropped(detail))) }
        if let resume = discoveryWaiters.removeValue(forKey: deviceId) { resume(.failure(BleClientError.dropped(detail))) }
        let waiters = disconnectWaiters.removeValue(forKey: deviceId) ?? []
        for done in waiters { done() }
        if let watch = dropWatchers.removeValue(forKey: deviceId) {
            watch("\(detail); peripheral=\(deviceId)")
        } else if wasTracked {
            logger?.warn("BLE: \(deviceId) dropped with no watcher (\(detail))")
        }
    }

    // MARK: - CBPeripheralDelegate

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        if let error {
            if let resume = discoveryWaiters.removeValue(forKey: deviceId) { resume(.failure(error)) }
            return
        }
        // Discover characteristics on every service so the log matches the RN discovery dump.
        for service in peripheral.services ?? [] {
            peripheral.discoverCharacteristics(nil, for: service)
        }
        if (peripheral.services ?? []).isEmpty, let resume = discoveryWaiters.removeValue(forKey: deviceId) {
            resume(.failure(BleClientError.dropped("no GATT services on \(deviceId)")))
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        if let error {
            if let resume = discoveryWaiters.removeValue(forKey: deviceId) { resume(.failure(error)) }
            return
        }
        logger?.cmd("BLE: service \(service.uuid.uuidString.lowercased())")
        for characteristic in service.characteristics ?? [] {
            var flags = ""
            flags += characteristic.properties.contains(.read) ? "R" : "-"
            flags += characteristic.properties.contains(.write) ? "W" : "-"
            flags += characteristic.properties.contains(.writeWithoutResponse) ? "w" : "-"
            flags += characteristic.properties.contains(.notify) ? "N" : "-"
            flags += characteristic.properties.contains(.indicate) ? "I" : "-"
            logger?.cmd("BLE:   char \(characteristic.uuid.uuidString.lowercased()) [\(flags)]")
        }
        // All services discovered their characteristics?
        let services = peripheral.services ?? []
        let complete = services.allSatisfy { $0.characteristics != nil }
        if complete, let resume = discoveryWaiters.removeValue(forKey: deviceId) {
            resume(.success(()))
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        guard let resume = notifyWaiters.removeValue(forKey: deviceId) else { return }
        if let error {
            resume(.failure(error))
        } else {
            resume(.success(()))
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        if let error {
            let detail = error.localizedDescription
            logger?.error("BLE: notification error on \(deviceId): \(detail)")
            if let watch = dropWatchers.removeValue(forKey: deviceId) {
                watch("notification error: \(detail)")
            }
            return
        }
        guard let value = characteristic.value else {
            logger?.warn("BLE: notification with no value on \(deviceId)")
            return
        }
        let bytes = [UInt8](value)
        logger?.cmd("BLE: recv \(bytes.count) bytes on \(characteristic.uuid.uuidString.lowercased()) hex=\(ByteEncoding.bytesToHex(bytes))")
        let handler = notificationHandlers[deviceId]?[characteristic.uuid.uuidString.lowercased()]
        handler?(bytes)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        let deviceId = peripheral.identifier.uuidString
        guard let resume = writeWaiters.removeValue(forKey: deviceId) else { return }
        if let error {
            resume(.failure(error))
        } else {
            resume(.success(()))
        }
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        let deviceId = peripheral.identifier.uuidString
        let waiters = writeReadyWaiters.removeValue(forKey: deviceId) ?? []
        for resume in waiters { resume(.success(())) }
    }
}
