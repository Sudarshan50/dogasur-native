import SwiftUI

enum PillTone {
    case neutral, accent, warning, danger

    var background: Color {
        switch self {
        case .neutral: return Theme.colors.surfaceRaised
        case .accent: return Theme.colors.accentSoft
        case .warning: return Theme.colors.warningSoft
        case .danger: return Theme.colors.dangerSoft
        }
    }

    var color: Color {
        switch self {
        case .neutral: return Theme.colors.textSecondary
        case .accent: return Theme.colors.accent
        case .warning: return Theme.colors.warning
        case .danger: return Theme.colors.danger
        }
    }

    var border: Color {
        switch self {
        case .neutral: return Theme.colors.outline
        default: return .clear
        }
    }
}

/// M11 live-dot halo: 6 → 14pt, opacity .22 → 0 over 800ms, every 3.2s,
/// only while fresh and in the foreground.
struct LiveDot: View {
    var color: Color = Theme.colors.accent
    var active = true
    var size: CGFloat = 8

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        let animate = active && scenePhase == .active && !reduceMotion
        ZStack {
            Circle()
                .fill(color)
                .frame(width: size, height: size)
                .scaleEffect(animate && pulse ? 14 / size : 1)
                .opacity(animate && pulse ? 0 : 0.22)
            Circle()
                .fill(color)
                .frame(width: size, height: size)
        }
        .frame(width: size, height: size)
        .onAppear {
            guard animate else { return }
            withAnimation(.easeOut(duration: 0.8).delay(2.4).repeatForever(autoreverses: false)) {
                pulse = true
            }
        }
        .onDisappear { pulse = false }
        .accessibilityHidden(true)
    }
}

struct StatusPill: View {
    let label: String
    var tone: PillTone = .neutral
    var live = false

    var body: some View {
        HStack(spacing: Theme.spacing.sm) {
            if live {
                LiveDot(color: tone.color, size: 6)
            }
            Text(label)
                .font(.system(size: Theme.typography.caption, weight: .bold))
                .tracking(0.4)
                .foregroundStyle(tone.color)
                .lineLimit(1)
        }
        .padding(.horizontal, Theme.spacing.ms)
        .frame(minHeight: 28)
        .background(tone.background)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(tone.border, lineWidth: 0.5))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
    }
}
