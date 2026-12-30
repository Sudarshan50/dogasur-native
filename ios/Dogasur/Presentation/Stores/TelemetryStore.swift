import Foundation

/// The ride screen's view of the observation store, with the freshness contract:
/// readings go stale 7.5s after the last report; a known-broken link invalidates them
/// immediately; a missing field never refreshes a previous value; unknown is "—", never 0.
@MainActor
final class TelemetryStore: ObservableObject {
    @Published private(set) var latest: VehicleTelemetry?
    @Published private(set) var fresh = false
    /// An actual reconnect attempt is in flight ("Reconnecting…" shows only then).
    @Published private(set) var reconnecting = false
    @Published private(set) var updatedAtMs: Int64?

    private static let staleAfterSeconds: TimeInterval = 7.5
    private static let coalesceSeconds: TimeInterval = 0.25 // gauge coalesced to ≤4 Hz

    private var lastSampleUptimeNs: UInt64?
    private var lastSample: TelemetrySample?
    private var linkBroken = false
    private var lastTransitionKey = ""
    private var lastPublishUptimeNs: UInt64 = 0
    private var coalesceTask: Task<Void, Never>?
    private var freshnessTask: Task<Void, Never>?
    private var unsubscribe: (@Sendable () -> Void)?
    private var pendingSample: TelemetrySample?

    func bind(observation: LockObservationStore) {
        guard unsubscribe == nil else { return }
        freshnessTask?.cancel()
        Task { @MainActor [weak self] in
            self?.unsubscribe = await observation.subscribe { [weak self] in
                Task { @MainActor in
                    await self?.ingestFromStore(observation)
                }
            }
        }
        freshnessTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled else { return }
                self?.recomputeFresh()
            }
        }
        Task { @MainActor in
            await ingestFromStore(observation)
        }
    }

    /// Engine link truth: a broken link invalidates readings NOW; `reconnecting` is shown
    /// only while an actual attempt runs.
    func setLinkState(broken: Bool, reconnecting: Bool) {
        let brokenChanged = linkBroken != broken
        linkBroken = broken
        self.reconnecting = reconnecting
        if brokenChanged {
            recomputeFresh()
        }
    }

    func reset() {
        latest = nil
        fresh = false
        lastSampleUptimeNs = nil
        lastSample = nil
        lastTransitionKey = ""
        pendingSample = nil
        updatedAtMs = nil
        coalesceTask?.cancel()
        coalesceTask = nil
    }

    private func ingestFromStore(_ observation: LockObservationStore) async {
        guard let sample = await observation.latest() else { return }
        lastSampleUptimeNs = sample.receivedAtUptimeNs
        lastSample = sample
        pendingSample = sample
        let transitionKey = "\(sample.merged.wheelLocked?.description ?? "?")|\(sample.merged.ignitionOn?.description ?? "?")|\(sample.merged.faultActive?.description ?? "?")"
        let isTransition = transitionKey != lastTransitionKey
        lastTransitionKey = transitionKey
        // Transitions publish immediately; ordinary readings coalesce to ≤4 Hz.
        if isTransition {
            publishPending()
        } else {
            let elapsed = Double(DispatchTime.now().uptimeNanoseconds - lastPublishUptimeNs) / 1_000_000_000
            if elapsed >= TelemetryStore.coalesceSeconds {
                publishPending()
            } else if coalesceTask == nil {
                let wait = TelemetryStore.coalesceSeconds - elapsed
                coalesceTask = Task { @MainActor [weak self] in
                    try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                    guard !Task.isCancelled else { return }
                    self?.coalesceTask = nil
                    self?.publishPending()
                }
            }
        }
        recomputeFresh()
    }

    private func publishPending() {
        guard let sample = pendingSample else { return }
        pendingSample = nil
        lastPublishUptimeNs = DispatchTime.now().uptimeNanoseconds
        // Surfaces consume the per-field-fresh projection: each field expires from its
        // own receive time; an old merged field never re-publishes as fresh.
        latest = sample.projectedFresh(maxFieldAgeSeconds: TelemetryStore.staleAfterSeconds)
        updatedAtMs = sample.receivedAtUtcMs
    }

    private func recomputeFresh() {
        guard !linkBroken, let lastSampleUptimeNs else {
            fresh = false
            republishProjectionIfChanged()
            return
        }
        let elapsed = Double(DispatchTime.now().uptimeNanoseconds - lastSampleUptimeNs) / 1_000_000_000
        fresh = elapsed <= TelemetryStore.staleAfterSeconds
        // Fields expire from their own receive times; re-project so expiring fields dash.
        republishProjectionIfChanged()
    }

    private func republishProjectionIfChanged() {
        guard let sample = lastSample else { return }
        let projected = sample.projectedFresh(maxFieldAgeSeconds: TelemetryStore.staleAfterSeconds)
        guard !equivalentToLatest(projected) else { return }
        latest = projected
    }

    private func equivalentToLatest(_ p: VehicleTelemetry) -> Bool {
        guard let l = latest else { return false }
        return l.speedKmh == p.speedKmh && l.socPercent == p.socPercent && l.rangeKm == p.rangeKm &&
            l.odometerKm == p.odometerKm && l.tripKm == p.tripKm &&
            l.ignitionOn == p.ignitionOn && l.wheelLocked == p.wheelLocked && l.faultActive == p.faultActive &&
            l.packVoltage == p.packVoltage && l.packCurrent == p.packCurrent && l.packTempC == p.packTempC &&
            l.bmsState == p.bmsState && l.thermalRunaway == p.thermalRunaway &&
            l.mcsTempC == p.mcsTempC && l.mcuState == p.mcuState && l.operatingMode == p.operatingMode &&
            l.internalBatteryV == p.internalBatteryV && l.externalBatteryV == p.externalBatteryV &&
            l.internalCharging == p.internalCharging && l.gsmSignal == p.gsmSignal
    }

    /// "Updated just now" / "Updated 12 s ago" for the details sheet.
    func updatedAgoText(now: Date = Date()) -> String {
        guard let updatedAtMs else { return "Waiting for the bike" }
        let seconds = max(0, Int((now.timeIntervalSince1970 * 1000 - Double(updatedAtMs)) / 1000))
        if seconds < 5 { return "Updated just now" }
        if seconds < 60 { return "Updated \(seconds)\u{00A0}s ago" }
        return "Updated \(seconds / 60)\u{00A0}min ago"
    }
}
