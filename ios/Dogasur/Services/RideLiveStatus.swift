import ActivityKit
import Foundation

enum RideSurfaceState: String, Sendable {
    case riding
    case lowBattery = "low-battery"
    case reconnecting
    case stopping
}

/// Drives the system ride surfaces (Live Activity / Dynamic Island) from the engine's
/// observation stream. Publication cadence 2s; state transitions publish immediately.
/// Staleness uses ActivityKit's real `staleDate` mechanism.
protocol RideLiveStatusProtocol: AnyObject, Sendable {
    func start(bikeName: String, startedAt: Int64, rideID: UUID)
    func setState(_ state: RideSurfaceState)
    func ingest(_ sample: TelemetrySample)
    func stop()
}

final class RideLiveStatus: RideLiveStatusProtocol, @unchecked Sendable {
    private static let lowBatteryPercent = 20.0
    private static let minUpdateMs: Int64 = 2_000
    /// How long a published reading stays fresh before the system marks it stale.
    private static let staleAfterSeconds: TimeInterval = 8

    private var bikeName: String?
    private var rideID: UUID?
    private var startedAt: Int64 = 0
    private var state: RideSurfaceState = .riding
    private var lastPublishAt: Int64 = 0
    private var lastSample: TelemetrySample?
    private let controller = RideLiveActivityController()
    private let lock = NSLock()

    func start(bikeName: String, startedAt: Int64, rideID: UUID) {
        lock.lock()
        self.bikeName = bikeName
        self.rideID = rideID
        self.startedAt = startedAt
        state = .riding
        lastPublishAt = 0
        lastSample = nil
        lock.unlock()
        controller.start(bikeName: bikeName, startedAt: startedAt, rideID: rideID)
    }

    func setState(_ state: RideSurfaceState) {
        lock.lock()
        guard bikeName != nil, self.state != state else {
            lock.unlock()
            return
        }
        self.state = state
        lock.unlock()
        // State transitions publish immediately (entering low battery / stopping must not
        // wait for the cadence gate).
        publish(force: true)
    }

    func ingest(_ sample: TelemetrySample) {
        lock.lock()
        lastSample = sample
        if bikeName != nil {
            if state == .riding, let soc = sample.merged.socPercent, soc < RideLiveStatus.lowBatteryPercent {
                state = .lowBattery
            } else if state == .lowBattery, let soc = sample.merged.socPercent, soc >= RideLiveStatus.lowBatteryPercent {
                state = .riding
            }
        }
        lock.unlock()
        publish(force: false)
    }

    func stop() {
        lock.lock()
        let name = bikeName
        let rideID = self.rideID
        let startedAt = self.startedAt
        bikeName = nil
        self.rideID = nil
        lastSample = nil
        state = .riding
        lastPublishAt = 0
        lock.unlock()
        if let name, let rideID {
            controller.stop(bikeName: name, startedAt: startedAt, rideID: rideID)
        }
    }

    private func publish(force: Bool) {
        lock.lock()
        let name = bikeName
        let rideID = self.rideID
        let now = epochMs()
        if !force, now - lastPublishAt < RideLiveStatus.minUpdateMs {
            lock.unlock()
            return
        }
        lastPublishAt = now
        let state = self.state
        let sample = lastSample
        let startedAt = self.startedAt
        lock.unlock()
        guard let name, let rideID else { return }

        // The same per-field-fresh projection every surface consumes.
        let merged = sample?.projectedFresh(maxFieldAgeSeconds: RideLiveStatus.staleAfterSeconds)
        let showReadings = state != .stopping && state != .reconnecting
        let content = RideAttributes.ContentState(
            bikeName: name,
            state: state.rawValue,
            speedKmh: showReadings ? merged?.speedKmh : nil,
            socPercent: showReadings ? merged?.socPercent : nil,
            rangeKm: showReadings ? merged?.rangeKm : nil,
            startedAt: TimeInterval(startedAt) / 1000
        )
        controller.update(content, rideID: rideID, staleAfter: RideLiveStatus.staleAfterSeconds)
    }
}

/// Owns the ActivityKit lifecycle — ONE activity bound to the durable ride ID.
/// Reconnects update it in place; launch reconciles orphans so a failed reconnect
/// can't strand one.
final class RideLiveActivityController: @unchecked Sendable {
    private var activity: Activity<RideAttributes>?
    private var activityRideID: UUID?
    private let lock = NSLock()

    func start(bikeName: String, startedAt: Int64, rideID: UUID) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        lock.lock()
        let current = activityRideID
        lock.unlock()
        if current == rideID, activity != nil {
            // Same ride: update in place, never a second activity.
            return
        }
        // Reconcile orphans (including any from a previous app life) before starting.
        endAllExcept(rideID: nil)
        let content = RideAttributes.ContentState(
            bikeName: bikeName,
            state: RideSurfaceState.riding.rawValue,
            speedKmh: nil,
            socPercent: nil,
            rangeKm: nil,
            startedAt: TimeInterval(startedAt) / 1000
        )
        do {
            let activity = try Activity<RideAttributes>.request(
                attributes: RideAttributes(rideID: rideID.uuidString),
                contentState: content,
                pushType: nil
            )
            lock.lock()
            self.activity = activity
            self.activityRideID = rideID
            lock.unlock()
        } catch {
            // Live Activities are best-effort; the ride never depends on them.
        }
    }

    func update(_ content: RideAttributes.ContentState, rideID: UUID, staleAfter: TimeInterval) {
        lock.lock()
        let activity = self.activity
        let matches = activityRideID == rideID
        lock.unlock()
        guard let activity, matches else { return }
        let activityContent = ActivityContent(state: content, staleDate: Date().addingTimeInterval(staleAfter))
        Task {
            await activity.update(activityContent)
        }
    }

    func stop(bikeName: String, startedAt: Int64, rideID: UUID) {
        lock.lock()
        let activity = self.activity
        let matches = activityRideID == rideID
        self.activity = nil
        self.activityRideID = nil
        lock.unlock()
        let final = RideAttributes.ContentState(
            bikeName: bikeName,
            state: RideSurfaceState.stopping.rawValue,
            speedKmh: nil,
            socPercent: nil,
            rangeKm: nil,
            startedAt: TimeInterval(startedAt) / 1000
        )
        if matches, let activity {
            Task {
                await activity.end(ActivityContent(state: final, staleDate: Date()), dismissalPolicy: .immediate)
            }
        }
        // Anything left behind for this ride is reconciled too.
        endAllExcept(rideID: nil)
    }

    /// Ends every Dogasur activity except the one for `rideID` (nil = end all).
    private func endAllExcept(rideID: UUID?) {
        for activity in Activity<RideAttributes>.activities {
            if let rideID, activity.attributes.rideID == rideID.uuidString {
                lock.lock()
                self.activity = activity
                self.activityRideID = rideID
                lock.unlock()
                continue
            }
            Task {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }
}
