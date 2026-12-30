import Foundation

/// Write side of the log. Data and service layers depend on this, never on a concrete sink.
public protocol Logger: AnyObject, Sendable {
    func log(_ level: LogLevel, _ message: String)
}

public extension Logger {
    func info(_ message: String) { log(.info, message) }
    func cmd(_ message: String) { log(.cmd, message) }
    func ok(_ message: String) { log(.ok, message) }
    func warn(_ message: String) { log(.warn, message) }
    func error(_ message: String) { log(.error, message) }
}

/// Read side of the log (storage subscribes to the bus through this).
public protocol LogReader: AnyObject, Sendable {
    func subscribe(_ subscriber: @escaping @Sendable (LogEntry) -> Void) -> @Sendable () -> Void
}
