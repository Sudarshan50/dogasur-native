import Foundation

// MARK: - signal

func signalLevel(_ rssi: Int?) -> Int {
    guard let rssi else { return 0 }
    if rssi >= -60 { return 4 }
    if rssi >= -75 { return 3 }
    if rssi >= -85 { return 2 }
    return 1
}

func signalLabel(_ rssi: Int?) -> String {
    guard let rssi else { return "Signal unknown" }
    if rssi >= -60 { return "Strong signal" }
    if rssi >= -75 { return "Fair signal" }
    return "Weak signal"
}

// MARK: - ride time

func rideMs(_ ride: RideRecord, now: Int64) -> Int64 {
    let start = RideTimeFormat.parseISODate(ride.startedAt) ?? now
    let end = ride.endedAt.flatMap { RideTimeFormat.parseISODate($0) } ?? now
    return max(0, end - start)
}

/// 45s, 35m, 1h 05m.
func formatDuration(_ ms: Int64) -> String {
    let seconds = max(0, ms / 1000)
    if seconds < 60 { return "\(seconds)s" }
    let minutes = seconds / 60
    if minutes < 60 { return "\(minutes)m" }
    return "\(minutes / 60)h \(String(format: "%02d", minutes % 60))m"
}

/// Stopwatch style: 04:09, 1:02:09 with zero-padded hours.
func formatElapsed(_ ms: Int64) -> String {
    let total = max(0, ms / 1000)
    let hours = total / 3600
    let minutes = (total % 3600) / 60
    let seconds = total % 60
    if hours > 0 {
        return String(format: "%02d:%02d:%02d", hours, minutes, seconds)
    }
    return String(format: "%02d:%02d", minutes, seconds)
}

func formatClock(_ iso: String) -> String {
    guard let ms = RideTimeFormat.parseISODate(iso) else { return iso }
    let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000)
    let formatter = DateFormatter()
    formatter.timeStyle = .short
    formatter.dateStyle = .none
    return formatter.string(from: date)
}

private func startOfDay(_ ms: Int64) -> Int64 {
    let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000)
    return Int64(Calendar.current.startOfDay(for: date).timeIntervalSince1970 * 1000)
}

func dayLabel(_ ms: Int64, now: Int64) -> String {
    let day = startOfDay(ms)
    let today = startOfDay(now)
    if day == today { return "Today" }
    if day == startOfDay(today - 86_400_000) { return "Yesterday" }
    let date = Date(timeIntervalSince1970: TimeInterval(day) / 1000)
    let sameYear = Calendar.current.component(.year, from: date) == Calendar.current.component(.year, from: Date())
    let formatter = DateFormatter()
    formatter.dateFormat = sameYear ? "EEE d MMM" : "EEE d MMM yyyy"
    return formatter.string(from: date)
}

struct RideTotals {
    let riding: Int
    let ridesToday: Int
    let timeTodayMs: Int64
}

func rideTotals(_ log: RideLog, now: Int64) -> RideTotals {
    let today = startOfDay(now)
    let rides = log.active + log.history
    // A ride belongs to "today" if any part of it overlaps [start of today, now].
    let activeToday = rides.filter { ride in
        let start = RideTimeFormat.parseISODate(ride.startedAt) ?? now
        let end = ride.endedAt.flatMap { RideTimeFormat.parseISODate($0) } ?? now
        return start <= now && end >= today
    }
    return RideTotals(
        riding: log.active.count,
        ridesToday: activeToday.count,
        timeTodayMs: activeToday.reduce(0) { sum, ride in
            let start = RideTimeFormat.parseISODate(ride.startedAt) ?? now
            let end = ride.endedAt.flatMap { RideTimeFormat.parseISODate($0) } ?? now
            return sum + max(0, min(end, now) - max(start, today))
        }
    )
}

struct RideDay: Identifiable {
    let key: String
    let label: String
    let rides: [RideRecord]
    let totalMs: Int64

    var id: String { key }
}

/// Finished rides, newest first, grouped by the day they started.
func groupRidesByDay(_ rides: [RideRecord], now: Int64) -> [RideDay] {
    let sorted = rides.sorted { (RideTimeFormat.parseISODate($0.startedAt) ?? 0) > (RideTimeFormat.parseISODate($1.startedAt) ?? 0) }
    var days: [RideDay] = []
    for ride in sorted {
        let started = RideTimeFormat.parseISODate(ride.startedAt) ?? now
        let key = String(startOfDay(started))
        if let last = days.last, last.key == key {
            var rides = last.rides
            rides.append(ride)
            days[days.count - 1] = RideDay(key: key, label: last.label, rides: rides, totalMs: last.totalMs + rideMs(ride, now: now))
        } else {
            days.append(RideDay(key: key, label: dayLabel(started, now: now), rides: [ride], totalMs: rideMs(ride, now: now)))
        }
    }
    return days
}

// MARK: - BLE error copy

/// Bluetooth and protocol errors carry technical detail for the logs; riders get `fallback` instead.
func plainBleError(_ error: any Error, fallback: String) -> String {
    if let bleError = error as? BleClientError {
        switch bleError {
        case let .notFound(message, _):
            if message.contains("No Dogasur") {
                return "No Dogasur found nearby. Move closer and scan again."
            }
            return fallback
        case .notReady(let readiness):
            switch readiness {
            case .denied: return "Allow Bluetooth for Dogasur in Settings, then try again."
            case .off: return "Turn Bluetooth on, then try again."
            case .unsupported: return "This device does not support Bluetooth."
            case .ready: return fallback
            }
        default:
            return fallback
        }
    }
    if let engineError = error as? RideEngineError {
        switch engineError {
        case .verifyFailed:
            return "That did not finish. Move closer and try again."
        case .noRideToStop:
            return "No ride to stop."
        default:
            return fallback
        }
    }
    return fallback
}
