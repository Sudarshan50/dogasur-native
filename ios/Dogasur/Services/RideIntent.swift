import Foundation

enum RideIntentPhase: String, Codable, Sendable {
    case starting
    case holding
    case stopping
}

/// The rider's durable intent — one persisted fact, never inferred from link state.
///
/// A durable `.stopping` intent survives process death without claiming the lock engaged:
/// on relaunch the engine finishes the stop before anything else. `pendingActuation`
/// journals a mutating command the instant before dispatch, so a crash between the write
/// and the lock's effect reads as ambiguous (→ status query), never as truth.
struct RideIntent: Codable, Sendable {
    let rideID: UUID
    /// Monotonic per ride. STOP always commits a higher revision before any mutating write.
    let revision: Int
    let phase: RideIntentPhase
    let deviceId: String
    let deviceName: String
    let mode: CryptoMode
    let startedAt: Int64
    /// Negotiated session key — the only continuity evidence that survives process death.
    let sessionKey: [UInt8]?
    /// The mutating command in flight, if one was journaled before dispatch.
    let pendingActuation: String?
    let updatedAt: Int64

    func with(phase: RideIntentPhase, revision: Int? = nil, sessionKey: [UInt8]? = nil, pendingActuation: String? = nil) -> RideIntent {
        RideIntent(
            rideID: rideID,
            revision: revision ?? self.revision,
            phase: phase,
            deviceId: deviceId,
            deviceName: deviceName,
            mode: mode,
            startedAt: startedAt,
            sessionKey: sessionKey ?? self.sessionKey,
            pendingActuation: pendingActuation,
            updatedAt: epochMs()
        )
    }
}

enum RideIntentStoreError: Error, Equatable {
    /// The file exists but cannot be decoded — durable state is UNKNOWN, not "no ride".
    /// Actuation must stay inhibited until a retry succeeds.
    case corrupt
    case writeFailed
}

/// Atomic, versioned JSON persistence for the single durable intent (tmp write + rename).
/// Commits carry their revision; a delayed/stale commit never overwrites a newer one.
/// Persistence failures are thrown — an unconfirmed durable commit inhibits actuation.
actor RideIntentStore {
    private let fileURL: URL
    private var lastPersistedRevision: Int?

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        self.fileURL = base.appendingPathComponent("ride-intent.json")
    }

    enum ReadResult: Sendable {
        case absent
        case found(RideIntent)
    }

    /// Distinguishes "no ride" from "durable state unavailable/corrupt".
    func current() throws -> ReadResult {
        guard let data = try? Data(contentsOf: fileURL) else {
            lastPersistedRevision = nil
            return .absent
        }
        guard let intent = try? JSONDecoder().decode(RideIntent.self, from: data) else {
            throw RideIntentStoreError.corrupt
        }
        lastPersistedRevision = intent.revision
        return .found(intent)
    }

    func commit(_ intent: RideIntent) throws {
        if let lastPersistedRevision, intent.revision < lastPersistedRevision {
            // A delayed task must not overwrite a newer revision.
            return
        }
        guard let data = try? JSONEncoder().encode(intent) else {
            throw RideIntentStoreError.writeFailed
        }
        let tmp = fileURL.appendingPathExtension("tmp")
        do {
            try data.write(to: tmp, options: .atomic)
            try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
        } catch {
            throw RideIntentStoreError.writeFailed
        }
        lastPersistedRevision = intent.revision
    }

    /// Deletion is revision-gated too: only the owner of the current revision may clear it.
    func clear(ifRevision revision: Int? = nil) throws {
        if let revision, let lastPersistedRevision, revision < lastPersistedRevision {
            return
        }
        do {
            try FileManager.default.removeItem(at: fileURL)
        } catch CocoaError.fileNoSuchFile {
            // Already gone — deletion is idempotent.
        } catch {
            throw RideIntentStoreError.writeFailed
        }
        lastPersistedRevision = nil
    }
}
