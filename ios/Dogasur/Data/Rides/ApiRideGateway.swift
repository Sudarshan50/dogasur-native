import Foundation

final class ApiRideGateway: RideGateway, @unchecked Sendable {
    private let api: AuthApiClient

    init(api: AuthApiClient) {
        self.api = api
    }

    private struct StartBody: Encodable {
        let deviceName: String
        let deviceId: String
        let startedAgoMs: Int64
        let clientEventId: String
    }

    private struct StopBody: Encodable {
        let rideId: String
        let endedAgoMs: Int64
        let clientEventId: String
    }

    private struct StatusBody: Encodable {
        let rideId: String
    }

    private struct EndBody: Encodable {
        let rideId: String
    }

    private struct RideEnvelope: Decodable {
        let ride: RideRecord
    }

    func start(_ ride: RideStart, clientEventId: String) async throws -> String {
        let response: RideEnvelope = try await api.authorized("POST", "/v1/rides/start", body: StartBody(
            deviceName: ride.deviceName,
            deviceId: ride.deviceId,
            startedAgoMs: max(0, epochMs() - ride.startedAt),
            clientEventId: clientEventId
        ))
        return response.ride.id
    }

    func stop(rideId: String, endedAt: Int64, clientEventId: String) async throws {
        let _: EmptyResponse = try await api.authorized("POST", "/v1/rides/stop", body: StopBody(
            rideId: rideId,
            endedAgoMs: max(0, epochMs() - endedAt),
            clientEventId: clientEventId
        ))
    }

    func status(rideId: String) async throws -> RideRecord {
        let response: RideEnvelope = try await api.authorized("POST", "/v1/rides/status", body: StatusBody(rideId: rideId))
        return response.ride
    }

    func list() async throws -> RideLog {
        try await api.authorized("GET", "/v1/admin/rides")
    }

    func mine() async throws -> RideLog {
        try await api.authorized("GET", "/v1/rides/mine")
    }

    func end(rideId: String) async throws {
        let _: EmptyResponse = try await api.authorized("POST", "/v1/admin/rides/end", body: EndBody(rideId: rideId))
    }
}
