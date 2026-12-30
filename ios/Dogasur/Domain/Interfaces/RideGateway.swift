import Foundation

/// Ride records on the Dogasur API. Starting and stopping use the signed-in rider.
/// `clientEventId` is the outbox's stable event ID, sent as the idempotency key.
public protocol RideGateway: AnyObject, Sendable {
    func start(_ ride: RideStart, clientEventId: String) async throws -> String
    func stop(rideId: String, endedAt: Int64, clientEventId: String) async throws
    /// The signed-in rider's own ride, including whether it has ended.
    func status(rideId: String) async throws -> RideRecord
    /// Admin only.
    func list() async throws -> RideLog
    /// The signed-in rider's own rides (open + history), scoped to their account only.
    func mine() async throws -> RideLog
    /// Admin only. Closes a rider's open ride after their bike was locked.
    func end(rideId: String) async throws
}

/// Tells the API about the ride on this phone. Never throws and never blocks the ride.
public protocol RideReporting: AnyObject, Sendable {
    /// `onEndedRemotely` runs once if an admin ends this ride. The ride on screen should stop.
    func started(_ ride: RideStart, rideID: UUID, onEndedRemotely: (@Sendable () -> Void)?)
    func stopped(endedAt: Int64)
    /// Ends the current ride on the server immediately and awaits confirmation (for server-only stop).
    func stopNow(endedAt: Int64) async throws
    /// True only if `ride` is the server record corresponding to the ride currently held on this phone.
    func isCurrentRide(_ ride: RideRecord) -> Bool
}
