import SwiftUI

enum ButtonVariant {
    case primary, tonal, danger, dangerTonal, ghost

    var background: Color {
        switch self {
        case .primary: return Theme.colors.accent
        case .tonal: return Theme.colors.surfaceRaised
        case .danger: return Theme.colors.danger
        case .dangerTonal: return Theme.colors.dangerSoft
        case .ghost: return .clear
        }
    }

    var foreground: Color {
        switch self {
        case .primary: return Theme.colors.onAccent
        case .tonal: return Theme.colors.textPrimary
        case .danger: return Theme.colors.onDanger
        case .dangerTonal: return Theme.colors.danger
        case .ghost: return Theme.colors.textSecondary
        }
    }
}

enum ButtonSize {
    case lg, md, sm

    var height: CGFloat {
        switch self {
        case .lg: return 56
        case .md: return 48
        case .sm: return 44
        }
    }
}

/// The one button. Press feedback is the contract's primary scale (.98 / 80ms).
struct AppButton: View {
    let label: String
    var icon: String?
    var variant: ButtonVariant = .primary
    var size: ButtonSize = .lg
    var loading = false
    var disabled = false
    var accessibilityHint: String?
    let action: () -> Void

    @State private var pressed = false

    var body: some View {
        Button(action: {
            Haptics.tap()
            action()
        }) {
            HStack(spacing: Theme.spacing.sm) {
                if loading {
                    ProgressView()
                        .tint(variant.foreground)
                } else if let icon {
                    Image(systemName: icon)
                        .font(.system(size: size == .lg ? 20 : 18, weight: .semibold))
                }
                Text(label)
                    .font(.system(size: size == .lg ? Theme.typography.body : Theme.typography.label, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(variant.foreground)
            .frame(maxWidth: .infinity)
            .frame(minHeight: size.height)
            .padding(.horizontal, size == .sm ? Theme.spacing.md : Theme.spacing.lg)
            .background(variant.background)
            .clipShape(RoundedRectangle(cornerRadius: size == .sm ? Theme.radii.sm : Theme.radii.md, style: .continuous))
            .opacity(disabled && !loading ? 0.4 : 1)
            .scaleEffect(pressed ? 0.98 : 1)
        }
        .buttonStyle(PressFeedbackStyle(pressed: $pressed, scale: 0.98))
        .disabled(loading || disabled)
        .accessibilityLabel(label)
        .accessibilityHint(accessibilityHint ?? "")
        .accessibilityAddTraits(loading ? .updatesFrequently : [])
    }
}

/// Shared press feedback: scale down on touch-down, spring back on release.
struct PressFeedbackStyle: ButtonStyle {
    @Binding var pressed: Bool
    var scale: CGFloat = 0.98
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .onChange(of: configuration.isPressed) { isPressed in
                withAnimation(isPressed ? .easeOut(duration: 0.08) : Motion.touchSpring) {
                    pressed = isPressed && !reduceMotion
                }
            }
    }
}
