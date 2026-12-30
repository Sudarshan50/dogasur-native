import SwiftUI

/// The design tokens. Dark-only canvas; acid green accent.
enum Theme {
    enum colors {
        static let background = Color(hex: 0x0D0E0C)
        static let surface = Color(hex: 0x161814)
        static let surfaceRaised = Color(hex: 0x1E211C)
        static let surfaceHigh = Color(hex: 0x2A2E26)
        static let hairline = Color(hex: 0xE8F0DC).opacity(0.07)
        static let border = Color(hex: 0xE8F0DC).opacity(0.13)
        /// Control edges (inputs, outlined pills): meets 3:1 on background and surface.
        static let outline = Color(hex: 0xE8F0DC).opacity(0.40)
        static let textPrimary = Color(hex: 0xEDF0E7)
        static let textSecondary = Color(hex: 0xA9AE9F)
        /// Meets 4.5:1 on background, surface and surfaceRaised only.
        static let textTertiary = Color(hex: 0x8C9284)
        static let accent = Color(hex: 0xC5F25A)
        static let accentSoft = Color(hex: 0xC5F25A).opacity(0.12)
        static let accentGlow = Color(hex: 0xC5F25A).opacity(0.20)
        static let onAccent = Color(hex: 0x121903)
        static let warning = Color(hex: 0xFFB547)
        static let warningSoft = Color(hex: 0xFFB547).opacity(0.13)
        static let danger = Color(hex: 0xFF6A5C)
        static let dangerSoft = Color(hex: 0xFF6A5C).opacity(0.12)
        static let dangerBorder = Color(hex: 0xFF6A5C).opacity(0.30)
        static let onDanger = Color(hex: 0x220604)
        static let scrim = Color(hex: 0x040503).opacity(0.92)
        static let ripple = Color(hex: 0xEDF0E7).opacity(0.10)
    }

    enum spacing {
        static let xs: CGFloat = 4
        static let sm: CGFloat = 8
        static let ms: CGFloat = 12
        static let md: CGFloat = 16
        static let lg: CGFloat = 24
        static let xl: CGFloat = 32
        static let xxl: CGFloat = 48
    }

    enum radii {
        static let sm: CGFloat = 12
        static let md: CGFloat = 20
        static let lg: CGFloat = 28
        static let pill: CGFloat = 999
    }

    enum typography {
        static let hero: CGFloat = 72
        static let display: CGFloat = 34
        static let title: CGFloat = 24
        static let heading: CGFloat = 20
        static let body: CGFloat = 16
        static let label: CGFloat = 14
        static let caption: CGFloat = 12
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(
            red: Double((hex >> 16) & 0xff) / 255,
            green: Double((hex >> 8) & 0xff) / 255,
            blue: Double(hex & 0xff) / 255
        )
    }
}

extension Font {
    /// Tabular numerals for all telemetry.
    static func telemetry(_ size: CGFloat, weight: Font.Weight = .bold) -> Font {
        .system(size: size, weight: weight).monospacedDigit()
    }
}
