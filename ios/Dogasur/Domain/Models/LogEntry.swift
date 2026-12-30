import Foundation

public enum LogLevel: String, Sendable {
    case info
    case cmd
    case ok
    case warn
    case error
}

public struct LogEntry: Sendable {
    public let id: Int
    /// Local wall-clock time formatted as HH:MM:SS.mmm.
    public let timestamp: String
    public let level: LogLevel
    public let message: String

    public init(id: Int, timestamp: String, level: LogLevel, message: String) {
        self.id = id
        self.timestamp = timestamp
        self.level = level
        self.message = message
    }
}

/// Formats a Date as a zero-padded HH:MM:SS.mmm timestamp.
public func formatLogTimestamp(_ date: Date) -> String {
    let calendar = Calendar.current
    let h = calendar.component(.hour, from: date)
    let m = calendar.component(.minute, from: date)
    let s = calendar.component(.second, from: date)
    let ms = calendar.component(.nanosecond, from: date) / 1_000_000
    return String(format: "%02d:%02d:%02d.%03d", h, m, s, ms)
}
