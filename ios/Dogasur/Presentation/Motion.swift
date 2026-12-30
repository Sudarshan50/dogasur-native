import SwiftUI

/// The motion contract. Durations: base 240 / fast 160 / large 360.
/// Curves: entrance (0.20,0.80,0.20,1), exit (0.40,0,1,1), in-place (0.20,0,0,1).
enum Motion {
    static let fast: Double = 0.16
    static let base: Double = 0.24
    static let large: Double = 0.36

    static func entrance(_ duration: Double = base) -> Animation {
        .timingCurve(0.20, 0.80, 0.20, 1, duration: duration)
    }

    static func exit(_ duration: Double = base) -> Animation {
        .timingCurve(0.40, 0, 1, 1, duration: duration)
    }

    static func inPlace(_ duration: Double = base) -> Animation {
        .timingCurve(0.20, 0, 0, 1, duration: duration)
    }

    /// Touch spring: mass .9, stiffness 260, damping 22.
    static let touchSpring = Animation.interpolatingSpring(mass: 0.9, stiffness: 260, damping: 22)

    /// Moving-panel spring: mass 1, stiffness 320, damping 34.
    static func panelSpring(velocity: Double = 0) -> Animation {
        .interpolatingSpring(mass: 1, stiffness: 320, damping: 34, initialVelocity: velocity)
    }

    /// Reduced-motion contract: a 100ms dissolve or an immediate swap.
    static func reduced() -> Animation {
        .easeInOut(duration: 0.1)
    }

    /// Caps a drag-release velocity at the contract's 1600/s, expressed in the
    /// animation's unit space (fraction of `distance` per second).
    static func cappedPanelVelocity(pointsPerSecond: Double, distance: Double) -> Double {
        guard distance > 0 else { return 0 }
        let capped = max(-1600, min(1600, pointsPerSecond))
        return capped / distance
    }
}

/// Maps the contract onto transitions.
extension AnyTransition {
    static var contractIn: AnyTransition {
        .opacity.combined(with: .offset(y: 8))
    }
}

struct MotionEnvironmentKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var contractReduceMotion: Bool {
        get { self[MotionEnvironmentKey.self] }
        set { self[MotionEnvironmentKey.self] = newValue }
    }
}
