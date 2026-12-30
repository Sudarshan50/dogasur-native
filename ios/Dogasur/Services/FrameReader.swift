import Foundation

/// Buffers BLE notifications until a complete "YB…ED" frame arrives.
/// Frames that land before the waiter starts are queued so they are not lost.
/// Lock-guarded so `push` can be called straight from the CoreBluetooth queue.
final class FrameReader: @unchecked Sendable {
    private static let maxFrameBytes = 1024

    /// One `nextFrame` caller. `drain` delivers at most one frame per waiter; when the
    /// continuation is not attached yet the frame waits in `pending` (drain runs on the
    /// BLE queue while the awaiting side crosses executors).
    private final class Waiter {
        var continuation: CheckedContinuation<[UInt8], any Error>?
        var timeout: DispatchWorkItem?
        var pending: [UInt8]?
        var done = false
    }

    private struct Abort: Error { let reason: String }
    private struct ResponseTimeout: Error { let message: String }

    private var buffer: [UInt8] = []
    private var frames: [[UInt8]] = []
    private var waiters: [Waiter] = []
    private let lock = NSLock()
    private let logger: Logger?
    private let validate: (([UInt8]) -> Bool)?

    init(logger: Logger?, validate: (([UInt8]) -> Bool)? = nil) {
        self.logger = logger
        self.validate = validate
    }

    func push(_ bytes: [UInt8]) {
        lock.lock()
        buffer.append(contentsOf: bytes)
        drain()
        lock.unlock()
    }

    /// Drops anything already buffered. Called before each write so a stale
    /// notification is not treated as this command's response. The dropped frames are
    /// returned so the caller can classify unsolicited telemetry once before discarding.
    @discardableResult
    func flush() -> (frames: Int, bytes: Int, droppedFrames: [[UInt8]]) {
        lock.lock()
        let dropped = self.frames
        let bytes = buffer.count
        if !dropped.isEmpty || bytes > 0 {
            logger?.warn("BLE: reader dropping \(dropped.count) queued frame(s) and \(bytes) byte(s)")
        }
        self.frames = []
        buffer = []
        lock.unlock()
        return (dropped.count, bytes, dropped)
    }

    /// Immediately rejects any pending `nextFrame` waiters (e.g. when Stop interrupts keep-alive).
    func abort(_ reason: String) {
        lock.lock()
        let pending = waiters
        waiters = []
        if !pending.isEmpty {
            logger?.warn("BLE: aborting \(pending.count) pending frame waiter(s) (\(reason))")
        }
        lock.unlock()
        for waiter in pending {
            finish(waiter)
            waiter.continuation?.resume(throwing: Abort(reason: reason))
        }
    }

    /// Marks the waiter settled: removes it, cancels its timeout. Idempotent.
    private func finish(_ waiter: Waiter) {
        lock.lock()
        waiter.done = true
        waiter.timeout?.cancel()
        waiter.timeout = nil
        waiters.removeAll { $0 === waiter }
        lock.unlock()
    }

    func nextFrame(timeoutMs: Int64) async throws -> [UInt8] {
        lock.lock()
        if !frames.isEmpty {
            let frame = frames.removeFirst()
            lock.unlock()
            logger?.cmd("BLE: frame \(ByteEncoding.bytesToHex(frame))")
            return frame
        }
        let waiter = Waiter()
        waiters.append(waiter)
        lock.unlock()

        return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<[UInt8], any Error>) in
            lock.lock()
            if let pending = waiter.pending {
                // drain() delivered while the continuation was crossing executors.
                waiter.pending = nil
                lock.unlock()
                finish(waiter)
                logger?.cmd("BLE: frame \(ByteEncoding.bytesToHex(pending))")
                continuation.resume(returning: pending)
                return
            }
            waiter.continuation = continuation
            let timeout = DispatchWorkItem { [weak self, weak waiter] in
                guard let self, let waiter else { return }
                self.lock.lock()
                let armed = !waiter.done
                let message = "BLE response timeout after \(timeoutMs)ms (buffer=\(self.buffer.count) bytes, queuedFrames=\(self.frames.count))"
                let continuation = waiter.continuation
                waiter.continuation = nil
                self.lock.unlock()
                guard armed else { return }
                self.finish(waiter)
                self.logger?.error(message)
                continuation?.resume(throwing: ResponseTimeout(message: message))
            }
            waiter.timeout = timeout
            lock.unlock()
            DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + .milliseconds(Int(timeoutMs)), execute: timeout)
        }
    }

    private func deliver(_ waiter: Waiter, frame: [UInt8]) {
        waiter.timeout?.cancel()
        waiter.timeout = nil
        logger?.cmd("BLE: frame \(ByteEncoding.bytesToHex(frame)) (\(frame.count) bytes) delivered to waiter")
        if let continuation = waiter.continuation {
            waiter.continuation = nil
            waiter.done = true
            continuation.resume(returning: frame)
        } else {
            waiter.pending = frame
        }
    }

    private func drain() {
        while true {
            let start = indexOf(YC.msgStartResponse, from: 0)
            if start == -1 { return }
            var searchFrom = start + YC.msgStartResponse.count
            var matchedEnd = -1
            while searchFrom <= buffer.count - YC.msgEnd.count {
                let end = indexOf(YC.msgEnd, from: searchFrom)
                if end == -1 { break }
                let candidate = Array(buffer[start ..< (end + YC.msgEnd.count)])
                if validate?(candidate) ?? true {
                    matchedEnd = end
                    break
                }
                searchFrom = end + 1
            }
            if matchedEnd == -1 {
                if buffer.count - start > FrameReader.maxFrameBytes {
                    buffer.removeFirst(start + YC.msgStartResponse.count)
                    continue
                }
                return
            }
            let frame = Array(buffer[start ..< (matchedEnd + YC.msgEnd.count)])
            buffer.removeSubrange(start ..< (matchedEnd + YC.msgEnd.count))
            if !waiters.isEmpty {
                let waiter = waiters.removeFirst()
                deliver(waiter, frame: frame)
            } else {
                logger?.info("BLE: frame queued (\(frame.count) bytes) — write has not started waiting yet")
                frames.append(frame)
            }
        }
    }

    private func indexOf(_ needle: [UInt8], from: Int) -> Int {
        if needle.isEmpty || buffer.count < needle.count { return -1 }
        var i = from
        outer: while i <= buffer.count - needle.count {
            for j in 0 ..< needle.count where buffer[i + j] != needle[j] {
                i += 1
                continue outer
            }
            return i
        }
        return -1
    }
}
