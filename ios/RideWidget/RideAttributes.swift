import ActivityKit
import Foundation

/// Shared between the app and the widget extension (both targets compile this file).
/// `rideID` binds one Live Activity to the durable ride — reconnects update it in place.
public struct RideAttributes: ActivityAttributes {
    public let rideID: String

    public struct ContentState: Codable, Hashable {
        public var bikeName: String
        public var state: String // "riding" | "low-battery" | "reconnecting" | "stopping"
        public var speedKmh: Double?
        public var socPercent: Double?
        public var rangeKm: Double?
        /// Epoch seconds, drives the elapsed timer.
        public var startedAt: TimeInterval

        public init(bikeName: String, state: String, speedKmh: Double?, socPercent: Double?, rangeKm: Double?, startedAt: TimeInterval) {
            self.bikeName = bikeName
            self.state = state
            self.speedKmh = speedKmh
            self.socPercent = socPercent
            self.rangeKm = rangeKm
            self.startedAt = startedAt
        }
    }

    public init(rideID: String) {
        self.rideID = rideID
    }
}
