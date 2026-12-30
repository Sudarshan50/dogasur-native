import Foundation

public enum BleWriteType: String, Sendable {
    case withResponse
    case withoutResponse
}

/// Result of the system Bluetooth permission prompt.
public enum BleReadiness: String, Sendable {
    case ready
    case denied
    case off
    case unsupported
}

public struct BleScanWatch: Sendable {
    public let stop: @Sendable () async -> Void

    public init(stop: @escaping @Sendable () async -> Void) {
        self.stop = stop
    }
}

/// BLE transport abstraction (DIP). The service depends on this, never on CoreBluetooth.
public protocol BleClient: AnyObject, Sendable {
    /// Shows the system Bluetooth prompt and reports whether the radio can be used.
    func prepare() async -> BleReadiness

    /// Scans for all nearby YC locks (name "YC<mac>"), strongest signal first.
    /// `onUpdate` fires as soon as a device is seen and again on stronger readings.
    func scanForYcLocks(timeoutMs: Int64, onUpdate: (@Sendable ([BleDevice]) -> Void)?) async -> [BleDevice]

    /// Stops the in-progress `scanForYcLocks` scan early, resolving it with what was found so far.
    func stopScanNow()

    /// Scans until `stop` runs. Bikes quiet for longer than `windowMs` drop off the list.
    func watchYcLocks(windowMs: Int64, onUpdate: @escaping @Sendable ([BleDevice]) -> Void) async throws -> BleScanWatch

    /// Connects and discovers services/characteristics. The returned token identifies this
    /// connection; a later `disconnect` with an older token does not cancel a newer connection.
    func connect(_ deviceId: String) async throws -> Int

    /// Subscribes to notifications on a characteristic. Returns an unsubscribe function.
    func subscribe(
        _ deviceId: String,
        serviceUuid: String,
        characteristicUuid: String,
        onData: @escaping @Sendable ([UInt8]) -> Void
    ) async throws -> @Sendable () -> Void

    func write(_ deviceId: String, target: BleWriteTarget, bytes: [UInt8], writeType: BleWriteType) async throws

    /// Invokes `onDrop` once if the peripheral disconnects. The returned function stops watching.
    func watchDisconnect(_ deviceId: String, onDrop: @escaping @Sendable (String) -> Void) -> @Sendable () -> Void

    /// Disconnects. When `connectionToken` is set and is not the live connection, this does nothing.
    func disconnect(_ deviceId: String, connectionToken: Int?) async
}
