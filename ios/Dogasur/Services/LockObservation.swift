import Foundation

/// One classified telemetry sample. Carries its provenance (rideID, linkEpoch, receiveSeq)
/// and both clocks (UTC + monotonic uptime for freshness math that survives clock changes).
struct TelemetrySample: Sendable {
    let rideID: UUID
    let linkEpoch: Int
    let receiveSeq: Int
    let receivedAtUtcMs: Int64
    let receivedAtUptimeNs: UInt64
    /// The merged observation (a field missing from the packet keeps its previous value…).
    let merged: VehicleTelemetry
    /// …but NOT its freshness: per-field last-seen UTC ms, keyed by field name.
    let freshness: [String: Int64]

    /// The per-field-fresh snapshot every surface consumes: each field expires from its
    /// OWN receive time — a field the lock has not re-reported within `maxFieldAgeSeconds`
    /// projects as unknown ("—", never a refreshed old value).
    func projectedFresh(maxFieldAgeSeconds: TimeInterval, now: Date = Date()) -> VehicleTelemetry {
        let nowMs = Int64(now.timeIntervalSince1970 * 1000)
        let maxAgeMs = Int64(maxFieldAgeSeconds * 1000)
        func alive(_ field: TelemetryField) -> Bool {
            guard let seen = freshness[field.rawValue] else { return false }
            return nowMs - seen <= maxAgeMs
        }
        var out = VehicleTelemetry(updatedAt: receivedAtUtcMs)
        if alive(.speedKmh) { out.speedKmh = merged.speedKmh }
        if alive(.socPercent) { out.socPercent = merged.socPercent }
        if alive(.rangeKm) { out.rangeKm = merged.rangeKm }
        if alive(.odometerKm) { out.odometerKm = merged.odometerKm; out.tripKm = merged.tripKm }
        if alive(.packVoltage) { out.packVoltage = merged.packVoltage }
        if alive(.packCurrent) { out.packCurrent = merged.packCurrent }
        if alive(.packTempC) { out.packTempC = merged.packTempC }
        if alive(.bmsState) { out.bmsState = merged.bmsState }
        if alive(.thermalRunaway) { out.thermalRunaway = merged.thermalRunaway }
        if alive(.mcsTempC) { out.mcsTempC = merged.mcsTempC }
        if alive(.mcuState) { out.mcuState = merged.mcuState }
        if alive(.operatingMode) { out.operatingMode = merged.operatingMode }
        if alive(.internalBatteryV) { out.internalBatteryV = merged.internalBatteryV }
        if alive(.externalBatteryV) { out.externalBatteryV = merged.externalBatteryV }
        if alive(.internalCharging) { out.internalCharging = merged.internalCharging }
        if alive(.gsmSignal) { out.gsmSignal = merged.gsmSignal }
        if alive(.ignitionOn) { out.ignitionOn = merged.ignitionOn }
        if alive(.wheelLocked) { out.wheelLocked = merged.wheelLocked }
        // faultActive derives from the state fields; it is only as fresh as they are.
        if alive(.bmsState) || alive(.thermalRunaway) || alive(.mcuState) || alive(.operatingMode) {
            out.faultActive = merged.faultActive
        }
        return out
    }
}

/// The lock-observation fact store — distinct from rider intent and from backend reporting.
/// Values are only ever what the lock actually reported, stamped when they were seen.
actor LockObservationStore {
    private var sample: TelemetrySample?
    private var merged: VehicleTelemetry?
    private var freshness: [String: Int64] = [:]
    private var tripStartOdometerKm: Double?
    private var receiveSeq = 0
    private var rideID: UUID?
    private var listeners: [UUID: @Sendable () -> Void] = [:]

    func subscribe(_ listener: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
        let id = UUID()
        listeners[id] = listener
        return { [weak self] in
            Task { await self?.removeListener(id) }
        }
    }

    private func removeListener(_ id: UUID) {
        listeners.removeValue(forKey: id)
    }

    func latest() -> TelemetrySample? {
        sample
    }

    /// A new ride starts a new observation: no field may leak across rides.
    func reset(rideID: UUID) {
        self.rideID = rideID
        sample = nil
        merged = nil
        freshness = [:]
        tripStartOdometerKm = nil
        receiveSeq = 0
        for listener in listeners.values { listener() }
    }

    func clear() {
        sample = nil
        merged = nil
        freshness = [:]
        tripStartOdometerKm = nil
        rideID = nil
        for listener in listeners.values { listener() }
    }

    /// Classifies one packet into the observation. `packet` carries only the fields the
    /// lock included in THIS report; merge fills the rest from memory without re-stamping.
    func ingest(rideID: UUID, linkEpoch: Int, packet: VehicleTelemetry) {
        guard self.rideID == rideID else { return }
        receiveSeq += 1
        let mergedResult = mergeTelemetry(previous: merged, snapshot: packet, tripStartOdometerKm: tripStartOdometerKm)
        merged = mergedResult.telemetry
        tripStartOdometerKm = mergedResult.tripStartOdometerKm
        var fresh = freshness
        for field in TelemetryField.present(in: packet) {
            fresh[field.rawValue] = packet.updatedAt
        }
        freshness = fresh
        sample = TelemetrySample(
            rideID: rideID,
            linkEpoch: linkEpoch,
            receiveSeq: receiveSeq,
            receivedAtUtcMs: packet.updatedAt,
            receivedAtUptimeNs: DispatchTime.now().uptimeNanoseconds,
            merged: mergedResult.telemetry,
            freshness: fresh
        )
        for listener in listeners.values { listener() }
    }
}

enum TelemetryField: String, CaseIterable, Sendable {
    case speedKmh, socPercent, rangeKm, odometerKm, packVoltage, packCurrent, packTempC
    case bmsState, thermalRunaway, mcsTempC, mcuState, operatingMode
    case internalBatteryV, externalBatteryV, internalCharging, gsmSignal, ignitionOn, wheelLocked

    static func present(in t: VehicleTelemetry) -> [TelemetryField] {
        var out: [TelemetryField] = []
        if t.speedKmh != nil { out.append(.speedKmh) }
        if t.socPercent != nil { out.append(.socPercent) }
        if t.rangeKm != nil { out.append(.rangeKm) }
        if t.odometerKm != nil { out.append(.odometerKm) }
        if t.packVoltage != nil { out.append(.packVoltage) }
        if t.packCurrent != nil { out.append(.packCurrent) }
        if t.packTempC != nil { out.append(.packTempC) }
        if t.bmsState != nil { out.append(.bmsState) }
        if t.thermalRunaway != nil { out.append(.thermalRunaway) }
        if t.mcsTempC != nil { out.append(.mcsTempC) }
        if t.mcuState != nil { out.append(.mcuState) }
        if t.operatingMode != nil { out.append(.operatingMode) }
        if t.internalBatteryV != nil { out.append(.internalBatteryV) }
        if t.externalBatteryV != nil { out.append(.externalBatteryV) }
        if t.internalCharging != nil { out.append(.internalCharging) }
        if t.gsmSignal != nil { out.append(.gsmSignal) }
        if t.ignitionOn != nil { out.append(.ignitionOn) }
        if t.wheelLocked != nil { out.append(.wheelLocked) }
        return out
    }
}
