import Foundation

/// The bike-driven keep-alive policy for a held ride link.
///
/// The loop is notification-driven, not timer-driven: the lock streams telemetry
/// notifications, and each notification (which wakes the app via bluetooth-central in the
/// background) is the opportunity to write the keep-alive back inside that wake window.
/// This type owns the *decisions*; `UnlockService` owns the BLE execution:
///
/// - `pulseDue` — rate limit so a chatty lock does not get a write per notification.
/// - `idleGapExceeded` — watchdog: silence means the link is dead even if CoreBluetooth
///   has not noticed yet; the service reconnects.
/// - `drift` — an IGS report of power-off or wheel-locked mid-session must be corrected
///   immediately (CI1 → verify → CW0 → verify), not at the next cadence tick.
struct RideKeeper: Sendable {
    /// While a ride is on screen the lock must not sit in silence: its idle timer
    /// re-engages the wheel after the link goes quiet. CI1 + CW0 resets that timer.
    let keepAliveMs: Int64
    /// Foreground telemetry poll cadence (only reads status; the keep-alive holds power).
    let telemetryMs: Int64
    /// No notification for this long means the link is gone — reconnect.
    let idleGapMs: Int64
    /// A lock whose phone-side link died keeps the (zombie) session alive until its BLE
    /// supervision timeout fires; reconnects must keep retrying through that whole window.
    let recoverWindowMs: Int64
    /// Gap between reconnect attempts while riding out the supervision timeout.
    let recoverRetryMs: Int64
    /// Consecutive drift pulses that failed to correct the bike before escalating to reconnect.
    let driftEscalateAfter: Int

    static let standard = RideKeeper(
        keepAliveMs: 10_000,
        telemetryMs: 2_500,
        idleGapMs: 20_000,
        recoverWindowMs: 30_000,
        recoverRetryMs: 3_000,
        driftEscalateAfter: 3
    )

    func pulseDue(lastPulseAt: Int64, now: Int64) -> Bool {
        now - lastPulseAt >= keepAliveMs
    }

    func idleGapExceeded(lastActivityAt: Int64, now: Int64) -> Bool {
        now - lastActivityAt >= idleGapMs
    }

    /// IGS truth that must be corrected mid-session: the bike powered itself off or the
    /// wheel re-locked while a ride is held.
    func drift(_ telemetry: VehicleTelemetry) -> Bool {
        telemetry.ignitionOn == false || telemetry.wheelLocked == true
    }
}
