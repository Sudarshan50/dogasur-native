import Foundation

/// A ride as the admin sees it. Times are ISO strings; `endedAt` is nil while it is still going.
public struct RideRecord: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let riderId: String
    public let riderName: String
    public let deviceName: String
    public let startedAt: String
    public let endedAt: String?
}

public struct RideLog: Codable, Equatable, Sendable {
    public let active: [RideRecord]
    public let history: [RideRecord]
    /// The API's clock when it answered.
    public let serverTime: String
}

/// What the phone reports when a ride begins. `startedAt` is this phone's clock (epoch ms).
public struct RideStart: Sendable {
    public let deviceName: String
    public let deviceId: String
    public let startedAt: Int64

    public init(deviceName: String, deviceId: String, startedAt: Int64) {
        self.deviceName = deviceName
        self.deviceId = deviceId
        self.startedAt = startedAt
    }
}
