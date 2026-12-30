import Foundation

enum RideEventKind: String, Codable, Sendable {
    case start
    case stop
}

/// One backend-reporting fact. The event ID is stable (`rideID-seq`) so the server can
/// dedup and a crash between send and mark-sent never silently duplicates intent.
struct RideEvent: Codable, Sendable, Identifiable {
    let eventID: String
    let rideID: UUID
    let seq: Int
    let kind: RideEventKind
    let deviceName: String
    let deviceId: String
    let at: Int64
    var sent: Bool
    /// The server ride id returned by the accepted `start` (the `stop` event needs it).
    var serverRideId: String?

    var id: String { eventID }
}

/// Durable, per-ride ordered reporting outbox — the third persisted fact, kept strictly
/// separate from rider intent (what the human wants) and lock observation (what the lock said).
actor RideOutbox {
    private let fileURL: URL
    private var events: [RideEvent] = []

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        self.fileURL = base.appendingPathComponent("ride-outbox.json")
        if let data = try? Data(contentsOf: fileURL),
           let stored = try? JSONDecoder().decode([RideEvent].self, from: data) {
            events = stored
        }
    }

    func append(kind: RideEventKind, rideID: UUID, deviceName: String, deviceId: String, at: Int64) throws -> RideEvent {
        let seq = (events.filter { $0.rideID == rideID }.map(\.seq).max() ?? 0) + 1
        let event = RideEvent(
            eventID: "\(rideID.uuidString.lowercased())-\(seq)",
            rideID: rideID,
            seq: seq,
            kind: kind,
            deviceName: deviceName,
            deviceId: deviceId,
            at: at,
            sent: false,
            serverRideId: nil
        )
        events.append(event)
        try persist()
        return event
    }

    /// Unsent events in per-ride order.
    func pending() -> [RideEvent] {
        events.filter { !$0.sent }.sorted { $0.rideID == $1.rideID ? $0.seq < $1.seq : $0.at < $1.at }
    }

    func markSent(_ eventID: String, serverRideId: String?) throws {
        guard let index = events.firstIndex(where: { $0.eventID == eventID }) else { return }
        events[index].sent = true
        if let serverRideId {
            events[index].serverRideId = serverRideId
        }
        try persist()
    }

    /// The accepted server ride id for a ride, if the start ever landed.
    func serverRideId(for rideID: UUID) -> String? {
        events.last { $0.rideID == rideID && $0.serverRideId != nil }?.serverRideId ?? nil
    }

    /// Whether this ride has an unsent event of the given kind (join duplicates).
    func hasPending(kind: RideEventKind, rideID: UUID) -> Bool {
        events.contains { $0.rideID == rideID && $0.kind == kind && !$0.sent }
    }

    enum RideOutboxError: Error {
        case writeFailed
    }

    private func persist() throws {
        // Prune long-dead history: sent events beyond the newest 200 never report again.
        let sent = events.filter(\.sent)
        if sent.count > 200 {
            let excess = sent.count - 200
            var removed = 0
            events.removeAll { event in
                if event.sent && removed < excess {
                    removed += 1
                    return true
                }
                return false
            }
        }
        guard let data = try? JSONEncoder().encode(events) else {
            throw RideOutboxError.writeFailed
        }
        let tmp = fileURL.appendingPathExtension("tmp")
        do {
            try data.write(to: tmp, options: .atomic)
            try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
        } catch {
            throw RideOutboxError.writeFailed
        }
    }
}
