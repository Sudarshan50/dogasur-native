import Foundation

/// Reports the ride on this phone to the API in the background, through the durable
/// outbox. The ride itself never waits on the network: events are appended in lifecycle
/// order, then flushed per ride chain with their stable IDs as the idempotency key.
final class RideReporter: RideReporting, @unchecked Sendable {
    private static let retryDelaysMs: [Int64] = [2_000, 6_000]
    private static let statusEveryNs: UInt64 = 8_000_000_000
    private static let matchStartWindowMs: Int64 = 2 * 60 * 1_000

    private let rides: any RideGateway
    private let outbox: RideOutbox
    private let logger: any Logger

    private var currentRideID: UUID?
    private var currentStart: RideStart?
    private var resolvedServerId: String?
    private var onEnded: (@Sendable () -> Void)?
    /// Bumped to cancel the status watch when the ride ends locally.
    private var watchToken = 0
    private let lock = NSLock()
    /// The single flush owner: appends and flushes are serialized through one chain so
    /// lifecycle order (start before stop) can never invert and sends never double-fire.
    private var chain: Task<Void, Never> = Task {}

    init(rides: any RideGateway, outbox: RideOutbox, logger: any Logger) {
        self.rides = rides
        self.outbox = outbox
        self.logger = logger
    }

    private func enqueueReport(_ work: @escaping @Sendable () async -> Void) {
        let previous = chain
        chain = Task { [weak self] in
            _ = await previous.value
            guard let self else { return }
            await work()
        }
    }

    func started(_ ride: RideStart, rideID: UUID, onEndedRemotely: (@Sendable () -> Void)?) {
        lock.lock()
        onEnded = onEndedRemotely
        currentRideID = rideID
        currentStart = ride
        resolvedServerId = nil
        watchToken += 1
        let token = watchToken
        lock.unlock()
        enqueueReport {
            do {
                _ = try await self.outbox.append(kind: .start, rideID: rideID, deviceName: ride.deviceName, deviceId: ride.deviceId, at: ride.startedAt)
            } catch {
                self.logger.error("ride report: could not persist the start event (\(error.localizedDescription))")
            }
            await self.flush()
        }
        if onEndedRemotely != nil {
            Task { await self.watch(token: token, rideID: rideID) }
        }
    }

    func stopped(endedAt: Int64) {
        lock.lock()
        watchToken += 1
        onEnded = nil
        guard let rideID = currentRideID, let start = currentStart else {
            lock.unlock()
            return
        }
        currentRideID = nil
        currentStart = nil
        resolvedServerId = nil
        lock.unlock()
        enqueueReport {
            do {
                _ = try await self.outbox.append(kind: .stop, rideID: rideID, deviceName: start.deviceName, deviceId: start.deviceId, at: endedAt)
            } catch {
                self.logger.error("ride report: could not persist the stop event (\(error.localizedDescription))")
            }
            await self.flush()
        }
    }

    /// Rebinds the reporter to a ride that survived an app relaunch — no duplicate start
    /// event; the admin-end watch resumes with the server id persisted in the outbox.
    func rebindRestored(ride: RideStart, rideID: UUID, onEndedRemotely: (@Sendable () -> Void)?) {
        lock.lock()
        guard currentRideID == nil else {
            lock.unlock()
            return
        }
        onEnded = onEndedRemotely
        currentRideID = rideID
        currentStart = ride
        resolvedServerId = nil
        watchToken += 1
        let token = watchToken
        lock.unlock()
        enqueueReport {
            let serverId = await self.outbox.serverRideId(for: rideID)
            self.lock.lock()
            if self.currentRideID == rideID, self.resolvedServerId == nil {
                self.resolvedServerId = serverId
            }
            self.lock.unlock()
            await self.flush()
        }
        if onEndedRemotely != nil {
            Task { await self.watch(token: token, rideID: rideID) }
        }
    }

    /// Closes the current ride on the server and awaits confirmation (server-only end).
    /// Throws unless THIS ride's stop event was confirmed by the backend.
    func stopNow(endedAt: Int64) async throws {
        lock.lock()
        guard let rideID = currentRideID, let start = currentStart else {
            lock.unlock()
            throw RideEngineError.noRideToStop
        }
        watchToken += 1
        let token = watchToken
        let savedOnEnded = onEnded
        onEnded = nil
        lock.unlock()
        do {
            let stopPending = await outbox.hasPending(kind: .stop, rideID: rideID)
            if !stopPending {
                do {
                    _ = try await outbox.append(kind: .stop, rideID: rideID, deviceName: start.deviceName, deviceId: start.deviceId, at: endedAt)
                } catch {
                    logger.error("ride report: could not persist the stop event (\(error.localizedDescription))")
                }
            }
            try await flushThrowing(focusRideID: rideID)
            lock.lock()
            if currentRideID == rideID {
                currentRideID = nil
                currentStart = nil
                resolvedServerId = nil
            }
            lock.unlock()
        } catch {
            lock.lock()
            if currentRideID == rideID, watchToken == token {
                onEnded = savedOnEnded
                watchToken += 1
                let watchTokenNow = watchToken
                lock.unlock()
                Task { await self.watch(token: watchTokenNow, rideID: rideID) }
            } else {
                lock.unlock()
            }
            throw error
        }
    }

    func isCurrentRide(_ ride: RideRecord) -> Bool {
        lock.lock()
        let start = currentStart
        let serverId = resolvedServerId
        lock.unlock()
        guard let start else { return false }
        if let serverId {
            return ride.id == serverId
        }
        guard ride.deviceName.uppercased() == start.deviceName.uppercased() else { return false }
        guard let serverStart = RideTimeFormat.parseISODate(ride.startedAt) else { return false }
        return abs(serverStart - start.startedAt) <= RideReporter.matchStartWindowMs
    }

    // MARK: - flush

    /// Best-effort flush through the single owner: failures leave events pending.
    private func flush() async {
        do {
            try await flushThrowing(focusRideID: nil)
        } catch {
            logger.warn("ride report: flush failed (\(error.localizedDescription)) — events stay in the outbox")
        }
    }

    /// Flushes each ride's chain independently: an unrelated earlier failing event never
    /// consumes another ride's stop. Throws only if `focusRideID`'s chain is unconfirmed.
    private func flushThrowing(focusRideID: UUID?) async throws {
        var focusError: (any Error)?
        let pending = await outbox.pending()
        let rideIDs = Array(Set(pending.map(\.rideID)))
        for rideID in rideIDs {
            let chainEvents = pending.filter { $0.rideID == rideID }.sorted { $0.seq < $1.seq }
            do {
                try await flushChain(chainEvents)
            } catch {
                logger.warn("ride report: chain for \(rideID.uuidString.prefix(8)) is unconfirmed (\(error.localizedDescription))")
                if rideID == focusRideID {
                    focusError = error
                }
            }
        }
        if let focusError {
            throw focusError
        }
    }

    private func flushChain(_ events: [RideEvent]) async throws {
        for event in events {
            switch event.kind {
            case .start:
                let id = try await attempt("ride report start") {
                    try await self.rides.start(RideStart(deviceName: event.deviceName, deviceId: event.deviceId, startedAt: event.at), clientEventId: event.eventID)
                }
                do {
                    try await outbox.markSent(event.eventID, serverRideId: id)
                } catch {
                    logger.error("ride report: could not mark the start event sent (\(error.localizedDescription))")
                }
                lock.lock()
                if event.rideID == currentRideID {
                    resolvedServerId = id
                }
                lock.unlock()
                logger.info("ride report: started \(id)")
            case .stop:
                var serverId = await outbox.serverRideId(for: event.rideID)
                if serverId == nil {
                    // The start never landed: send it now (ordered per ride), then the stop.
                    let id = try await attempt("ride report late start") {
                        try await self.rides.start(RideStart(deviceName: event.deviceName, deviceId: event.deviceId, startedAt: event.at), clientEventId: "\(event.rideID.uuidString.lowercased())-1")
                    }
                    do {
                        try await outbox.markSent("\(event.rideID.uuidString.lowercased())-1", serverRideId: id)
                    } catch {
                        logger.error("ride report: could not mark the late start sent (\(error.localizedDescription))")
                    }
                    serverId = id
                    logger.info("ride report: late start \(id)")
                }
                guard let serverId else {
                    throw RideEngineError.stepFailed("ride report: no server ride to stop")
                }
                try await attempt("ride report stop") {
                    try await self.rides.stop(rideId: serverId, endedAt: event.at, clientEventId: event.eventID)
                }
                do {
                    try await outbox.markSent(event.eventID, serverRideId: nil)
                } catch {
                    logger.error("ride report: could not mark the stop event sent (\(error.localizedDescription))")
                }
                logger.info("ride report: stopped \(serverId)")
            }
        }
    }

    /// Retries with backoff, then THROWS: an exhausted attempt is a surfaced failure,
    /// never a silent nil.
    private func attempt<T>(_ label: String, _ action: () async throws -> T) async throws -> T {
        for index in 0 ... RideReporter.retryDelaysMs.count {
            do {
                return try await action()
            } catch {
                logger.warn("\(label) failed (\(error.localizedDescription))")
                guard index < RideReporter.retryDelaysMs.count else {
                    throw error
                }
                try? await Task.sleep(nanoseconds: UInt64(RideReporter.retryDelaysMs[index]) * 1_000_000)
            }
        }
        throw RideEngineError.stepFailed("\(label) failed")
    }

    // MARK: - admin-end watch

    /// Calls `onEnded` once when the server says an admin closed this ride.
    private func watch(token: Int, rideID: UUID) async {
        while true {
            lock.lock()
            let alive = token == watchToken && currentRideID == rideID && onEnded != nil
            lock.unlock()
            guard alive else { return }
            try? await Task.sleep(nanoseconds: RideReporter.statusEveryNs)
            lock.lock()
            let stillAlive = token == watchToken && currentRideID == rideID
            let serverId = resolvedServerId
            let notify = onEnded
            lock.unlock()
            guard stillAlive, let notify else { return }
            guard let serverId else {
                // The start has not landed yet; the flush keeps retrying it.
                await flush()
                continue
            }
            do {
                let ride = try await rides.status(rideId: serverId)
                if ride.endedAt != nil {
                    lock.lock()
                    guard token == watchToken else {
                        lock.unlock()
                        return
                    }
                    onEnded = nil
                    currentRideID = nil
                    currentStart = nil
                    resolvedServerId = nil
                    watchToken += 1
                    lock.unlock()
                    logger.info("ride report: an admin ended this ride")
                    notify()
                    return
                }
            } catch {
                logger.warn("ride report: status check failed (\(error.localizedDescription))")
            }
        }
    }
}

enum RideTimeFormat {
    /// Parses the API's ISO-8601 timestamps, with and without fractional seconds.
    static func parseISODate(_ value: String) -> Int64? {
        let withFraction = ISO8601DateFormatter()
        withFraction.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = withFraction.date(from: value) {
            return Int64(date.timeIntervalSince1970 * 1000)
        }
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        guard let date = plain.date(from: value) else { return nil }
        return Int64(date.timeIntervalSince1970 * 1000)
    }
}
