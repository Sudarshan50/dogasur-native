import SwiftUI

/// Shown while the saved sign-in is checked, and when the API cannot be reached.
struct BootScreen: View {
    var problem: String?
    var busy = false
    var onRetry: (() -> Void)?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spinning = false
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            Spacer()
            BrandMark(size: 96, glow: true)
                .scaleEffect(appeared || reduceMotion ? 1 : 0.6)
                .opacity(appeared ? 1 : 0)
            Text("Dogasur")
                .font(.system(size: Theme.typography.display, weight: .bold))
                .tracking(-0.8)
                .foregroundStyle(Theme.colors.textPrimary)
                .padding(.top, Theme.spacing.md)
                .accessibilityAddTraits(.isHeader)
            if let problem {
                VStack(spacing: Theme.spacing.sm) {
                    Image(systemName: "icloud.slash")
                        .font(.system(size: 24, weight: .semibold))
                        .foregroundStyle(Theme.colors.danger)
                    Text(problem)
                        .font(.system(size: Theme.typography.body))
                        .foregroundStyle(Theme.colors.textPrimary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 320)
                }
                .padding(.top, Theme.spacing.xl)
                .transition(.opacity.combined(with: .offset(y: 8)))
            } else {
                VStack(spacing: Theme.spacing.sm) {
                    ProgressArc()
                    Text("Checking your sign-in")
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                }
                .padding(.top, Theme.spacing.xl)
            }
            Spacer()
            if problem != nil, let onRetry {
                AppButton(label: "Try again", icon: "arrow.counterclockwise", loading: busy, action: onRetry)
                    .padding(.horizontal, Theme.spacing.lg)
                    .padding(.top, Theme.spacing.sm)
                    .padding(.bottom, Theme.spacing.md)
            }
        }
        .frame(maxWidth: .infinity)
        .background(Theme.colors.background)
        .animation(Motion.entrance(), value: problem != nil)
        .onAppear {
            if problem != nil {
                Haptics.error()
            }
            withAnimation(Motion.entrance(0.42)) {
                appeared = true
            }
        }
    }
}

/// The 28pt accent spinner arc.
struct ProgressArc: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var turns: Double = 0

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.3)
            .stroke(Theme.colors.accent, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
            .frame(width: 28, height: 28)
            .rotationEffect(.degrees(turns * 360))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.linear(duration: 0.9).repeatForever(autoreverses: false)) {
                    turns = 1
                }
            }
            .accessibilityHidden(true)
    }
}
