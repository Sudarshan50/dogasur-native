import Foundation

public struct VehicleTelemetry: Sendable {
    public var speedKmh: Double?
    public var socPercent: Double?
    public var rangeKm: Double?
    public var odometerKm: Double?
    public var tripKm: Double?
    public var packVoltage: Double?
    public var packCurrent: Double?
    public var packTempC: Double?
    public var bmsState: String?
    public var thermalRunaway: Bool?
    public var mcsTempC: Double?
    public var mcuState: String?
    public var operatingMode: String?
    public var internalBatteryV: Double?
    public var externalBatteryV: Double?
    public var internalCharging: Bool?
    public var gsmSignal: Int?
    public var ignitionOn: Bool?
    public var wheelLocked: Bool?
    public var faultActive: Bool?
    /// Epoch milliseconds of the packet that produced (or merged into) this snapshot.
    public var updatedAt: Int64

    public init(updatedAt: Int64) {
        self.updatedAt = updatedAt
    }
}
