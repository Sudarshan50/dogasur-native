import Foundation

/// In-memory log bus (pub/sub) — the single concrete `Logger`.
///
/// `log` never blocks the caller: entries are appended to the ring buffer and subscriber
/// delivery (file flush, mirrors) happens on a private serial queue, so the BLE wake path
/// never touches the filesystem. The buffer trims at the cap.
final class LogBus: Logger, LogReader, @unchecked Sendable {
    private static let maxEntries = 2_000
    private static let trimCount = 500

    private var entries: [LogEntry] = []
    private var subscribers: [UUID: @Sendable (LogEntry) -> Void] = [:]
    private var nextId = 1
    private let lock = NSLock()
    private let delivery = DispatchQueue(label: "dogasur.logs", qos: .utility)

    func log(_ level: LogLevel, _ message: String) {
        lock.lock()
        let entry = LogEntry(id: nextId, timestamp: formatLogTimestamp(Date()), level: level, message: message)
        nextId += 1
        entries.append(entry)
        if entries.count > LogBus.maxEntries {
            entries.removeFirst(LogBus.trimCount)
        }
        let subscribers = Array(self.subscribers.values)
        lock.unlock()

        delivery.async {
            for subscriber in subscribers {
                subscriber(entry)
            }
        }
        #if DEBUG
        print("[\(entry.timestamp)] [\(level.rawValue)] \(message)")
        #endif
    }

    func info(_ message: String) { log(.info, message) }
    func cmd(_ message: String) { log(.cmd, message) }
    func ok(_ message: String) { log(.ok, message) }
    func warn(_ message: String) { log(.warn, message) }
    func error(_ message: String) { log(.error, message) }

    func subscribe(_ subscriber: @escaping @Sendable (LogEntry) -> Void) -> @Sendable () -> Void {
        let id = UUID()
        lock.lock()
        subscribers[id] = subscriber
        lock.unlock()
        return { [weak self] in
            self?.lock.lock()
            self?.subscribers.removeValue(forKey: id)
            self?.lock.unlock()
        }
    }
}
