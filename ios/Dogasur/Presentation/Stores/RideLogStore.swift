import Foundation

/// The useRideLog port: loads when enabled, polls every 15s while polling is on.
@MainActor
final class RideLogStore: ObservableObject {
    @Published var log: RideLog?
    /// Server clock minus this phone's clock, so live timers stay right on a phone set to the wrong time.
    @Published var clockOffsetMs: Int64 = 0
    @Published var loading = false
    @Published var error: String?

    private static let refreshSeconds: UInt64 = 15_000_000_000

    private let rides: any RideGateway
    private let mine: Bool
    private var inFlight = false
    private var queued = false
    private var pollTask: Task<Void, Never>?

    init(rides: any RideGateway, mine: Bool) {
        self.rides = rides
        self.mine = mine
    }

    /// `mine` scopes to the signed-in rider's own rides; otherwise the admin's full log.
    func setEnabled(_ enabled: Bool, poll: Bool = true) {
        pollTask?.cancel()
        pollTask = nil
        guard enabled else {
            queued = false
            log = nil
            error = nil
            loading = false
            return
        }
        Task { await load() }
        if poll {
            pollTask = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: RideLogStore.refreshSeconds)
                    guard !Task.isCancelled else { return }
                    await self?.load()
                }
            }
        }
    }

    func refresh() {
        Task { await load() }
    }

    private func load() async {
        if inFlight {
            queued = true
            return
        }
        inFlight = true
        loading = true
        defer {
            inFlight = false
            loading = false
            if queued {
                queued = false
                Task { await load() }
            }
        }
        do {
            let next = mine ? try await rides.mine() : try await rides.list()
            clockOffsetMs = (RideTimeFormat.parseISODate(next.serverTime) ?? epochMs()) - epochMs()
            log = next
            error = nil
        } catch {
            if let unavailable = error as? AuthUnavailable {
                self.error = unavailable.message
            } else if let rejected = error as? AuthRejected {
                self.error = rejected.message
            } else {
                self.error = "Could not load rides. Try again."
            }
        }
    }

    /// Closes an open ride on the server (admin endpoint for the full log, rider stop
    /// endpoint for own log), then reloads.
    func endRide(_ rideId: String) async throws {
        if mine {
            try await rides.stop(rideId: rideId, endedAt: epochMs(), clientEventId: "manual-\(rideId)-\(epochMs())")
        } else {
            try await rides.end(rideId: rideId)
        }
        await load()
    }
}
