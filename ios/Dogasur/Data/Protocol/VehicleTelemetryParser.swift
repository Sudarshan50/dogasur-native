import Foundation

struct StatusPacket {
    let telemetry: VehicleTelemetry
    let ignition: Int?
    let wheel: Int?
}

private let statusD: UInt8 = 0x44
private let statusR: UInt8 = 0x52

private func parseTlvMap(_ bytes: [UInt8]) -> [UInt8: [UInt8]] {
    var map: [UInt8: [UInt8]] = [:]
    walkTlv(bytes) { tag, value in
        map[tag] = value
    }
    return map
}

private func u(_ bytes: [UInt8]?, width: Int) -> Int? {
    guard let bytes, bytes.count == width else { return nil }
    var value = 0
    for byte in bytes { value = value * 256 + (Int(byte) & 0xff) }
    return value
}

private func scale(_ value: Int?, _ factor: Double) -> Double? {
    guard let value else { return nil }
    return (Double(value) * factor * 1000).rounded() / 1000
}

private func offset(_ value: Int?, _ factor: Double, _ subtract: Double) -> Double? {
    guard let value else { return nil }
    return ((Double(value) * factor - subtract) * 1000).rounded() / 1000
}

private func bmsState(_ value: Int?) -> String? {
    guard let value else { return nil }
    if value >= 0 && value < bmsStates.count - 1 { return bmsStates[value] }
    return "Critical Fault"
}

private func mcuState(_ value: Int?) -> String? {
    guard let value else { return nil }
    if value >= 0 && value < mcuStates.count - 1 { return mcuStates[value] }
    return "ASC"
}

private func operatingMode(_ value: Int?) -> String? {
    guard let value else { return nil }
    if value >= 0 && value < operatingModes.count - 1 { return operatingModes[value] }
    return "Fault"
}

/// The firmware only decodes a status body when bytes 3–4 are "DR",
/// and `BLEDataProcessing.c` walks only the TLV length stored at bytes 5–6.
func parseStatusPacket(_ body: [UInt8]) -> StatusPacket? {
    guard body.count >= 7, body[3] == statusD, body[4] == statusR else { return nil }
    let declared = (Int(body[5]) << 8) | Int(body[6])
    let end = min(body.count, 7 + declared)
    let tlv = parseTlvMap(Array(body[7 ..< end]))
    var telemetry = VehicleTelemetry(updatedAt: Int64(Date().timeIntervalSince1970 * 1000))

    telemetry.socPercent = scale(u(tlv[IgsTlv.bmsStateOfCharge], width: 1), 0.5)
    telemetry.speedKmh = scale(u(tlv[IgsTlv.vehicleSpeed], width: 2), 0.1)
    telemetry.rangeKm = scale(u(tlv[IgsTlv.remainingMileage], width: 2), 0.1)
    telemetry.odometerKm = scale(u(tlv[IgsTlv.odometer], width: 4), 0.1)
    telemetry.packVoltage = scale(u(tlv[IgsTlv.bmsPackVoltage], width: 2), 0.01)
    telemetry.packCurrent = offset(u(tlv[IgsTlv.bmsPackCurrent], width: 4), 0.01, 655)
    telemetry.packTempC = offset(u(tlv[IgsTlv.bmsTemperature], width: 2), 0.25, 30)
    telemetry.bmsState = bmsState(u(tlv[IgsTlv.bmsState], width: 1))

    if let thermal = u(tlv[IgsTlv.bmsThermalRunaway], width: 1) {
        telemetry.thermalRunaway = thermal != 0
    }

    telemetry.mcsTempC = offset(u(tlv[IgsTlv.mcsTemperature], width: 1), 1, 50)
    telemetry.mcuState = mcuState(u(tlv[IgsTlv.mcuState], width: 1))
    telemetry.operatingMode = operatingMode(u(tlv[IgsTlv.operatingMode], width: 1))
    telemetry.internalBatteryV = scale(u(tlv[IgsTlv.internalBatteryVoltage], width: 2), 0.01)
    telemetry.externalBatteryV = scale(u(tlv[IgsTlv.externalBatteryVoltage], width: 2), 0.01)

    if let charging = u(tlv[IgsTlv.internalBatteryChargeStatus], width: 1) {
        telemetry.internalCharging = charging != 0
    }
    if let gsm = u(tlv[IgsTlv.gsmSignal], width: 1) {
        telemetry.gsmSignal = gsm
    }

    var ignition: Int? = nil
    if let value = u(tlv[IgsTlv.ignition], width: 1) {
        telemetry.ignitionOn = value != 0
        ignition = value
    }
    var wheel: Int? = nil
    if let value = u(tlv[IgsTlv.wheel], width: 1) {
        telemetry.wheelLocked = value != 0
        wheel = value
    }

    telemetry.faultActive = isFaultActive(telemetry)
    return StatusPacket(telemetry: telemetry, ignition: ignition, wheel: wheel)
}

private func isFaultActive(_ telemetry: VehicleTelemetry) -> Bool {
    telemetry.thermalRunaway == true ||
        telemetry.bmsState == "Fault" ||
        telemetry.bmsState == "Critical Fault" ||
        telemetry.mcuState == "Fault" ||
        telemetry.operatingMode == "Fault"
}

func mergeTelemetry(
    previous: VehicleTelemetry?,
    snapshot: VehicleTelemetry,
    tripStartOdometerKm: Double?
) -> (telemetry: VehicleTelemetry, tripStartOdometerKm: Double?) {
    var merged = previous ?? VehicleTelemetry(updatedAt: snapshot.updatedAt)
    if let v = snapshot.speedKmh { merged.speedKmh = v }
    if let v = snapshot.socPercent { merged.socPercent = v }
    if let v = snapshot.rangeKm { merged.rangeKm = v }
    if let v = snapshot.odometerKm { merged.odometerKm = v }
    if let v = snapshot.packVoltage { merged.packVoltage = v }
    if let v = snapshot.packCurrent { merged.packCurrent = v }
    if let v = snapshot.packTempC { merged.packTempC = v }
    if let v = snapshot.bmsState { merged.bmsState = v }
    if let v = snapshot.thermalRunaway { merged.thermalRunaway = v }
    if let v = snapshot.mcsTempC { merged.mcsTempC = v }
    if let v = snapshot.mcuState { merged.mcuState = v }
    if let v = snapshot.operatingMode { merged.operatingMode = v }
    if let v = snapshot.internalBatteryV { merged.internalBatteryV = v }
    if let v = snapshot.externalBatteryV { merged.externalBatteryV = v }
    if let v = snapshot.internalCharging { merged.internalCharging = v }
    if let v = snapshot.gsmSignal { merged.gsmSignal = v }
    if let v = snapshot.ignitionOn { merged.ignitionOn = v }
    if let v = snapshot.wheelLocked { merged.wheelLocked = v }
    merged.updatedAt = snapshot.updatedAt

    var baseline = tripStartOdometerKm
    if let odometer = merged.odometerKm {
        if baseline == nil { baseline = odometer }
        merged.tripKm = max(0, ((odometer - baseline!) * 10).rounded() / 10)
    }

    merged.faultActive = isFaultActive(merged)
    return (merged, baseline)
}

func hasTelemetry(_ telemetry: VehicleTelemetry) -> Bool {
    telemetry.socPercent != nil ||
        telemetry.speedKmh != nil ||
        telemetry.rangeKm != nil ||
        telemetry.odometerKm != nil ||
        telemetry.packVoltage != nil ||
        telemetry.ignitionOn != nil ||
        telemetry.wheelLocked != nil
}
