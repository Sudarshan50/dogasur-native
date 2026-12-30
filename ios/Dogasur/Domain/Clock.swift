import Foundation

/// Epoch milliseconds — the clock every layer agrees on.
func epochMs() -> Int64 {
    Int64(Date().timeIntervalSince1970 * 1000)
}
