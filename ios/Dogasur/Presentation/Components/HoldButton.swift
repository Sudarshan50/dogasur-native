import SwiftUI

/// Hold-to-stop (M15): a destructive action that needs a deliberate 1100ms press-and-hold
/// with a real-time fill and a dual-label mask (dark ink over fill). Eligibility is
/// measured as ONE uninterrupted press against a monotonic deadline — the animation
/// progress never decides. Cancels on early release, pointer leaving by 12pt, background,
/// disable, or disappear; a tap shows "Keep holding to stop" for 2.2s. VoiceOver gets a
/// confirmation dialog instead of the hold.
struct HoldButton: View {
    let label: String
    let busyLabel: String
    var icon: String?
    var loading = false
    var disabled = false
    var holdMs: Double = 1100
    let onComplete: () -> Void

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var progress: Double = 0
    @State private var holding = false
    /// A full release is required before the next hold can start (kills double-touch commits).
    @State private var mustRelease = false
    @State private var nudge = false
    @State private var session = 0
    @State private var confirmDialog = false

    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .leading) {
                labelContent(color: Theme.colors.danger, width: geometry.size.width)
                Rectangle()
                    .fill(Theme.colors.danger)
                    .frame(width: max(0, geometry.size.width * progress))
                    .overlay(alignment: .leading) {
                        labelContent(color: Theme.colors.onDanger, width: geometry.size.width)
                            .mask(alignment: .leading) {
                                Rectangle()
                                    .frame(width: max(0, geometry.size.width * progress))
                            }
                    }
                    .allowsHitTesting(false)
            }
            .frame(minHeight: 56)
            .background(Theme.colors.dangerSoft)
            .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous)
                    .stroke(Theme.colors.dangerBorder, lineWidth: 1)
            )
            .opacity(disabled && !loading ? 0.4 : 1)
            .contentShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        if abs(value.translation.width) > 12 || abs(value.translation.height) > 12 {
                            cancelHold()
                            return
                        }
                        beginHold()
                    }
                    .onEnded { _ in
                        endHold()
                    }
            )
            .accessibilityLabel(label)
            .accessibilityHint("Press and hold to confirm")
            .accessibilityActions {
                Button(label) { confirmDialog = true }
            }
            .confirmationDialog(label, isPresented: $confirmDialog, titleVisibility: .visible) {
                Button(label, role: .destructive) {
                    Haptics.commit()
                    onComplete()
                }
                Button("Cancel", role: .cancel) {}
            }
        }
        .frame(minHeight: 56)
        .onChange(of: scenePhase) { phase in
            if phase != .active {
                cancelHold()
            }
        }
        .onChange(of: loading) { isLoading in
            if isLoading { cancelHold() }
            withAnimation(Motion.inPlace()) { progress = 0 }
        }
        .onChange(of: disabled) { isDisabled in
            if isDisabled { cancelHold() }
        }
        .onDisappear {
            session += 1
            holding = false
            mustRelease = false
            progress = 0
        }
    }

    private func labelContent(color: Color, width: CGFloat) -> some View {
        HStack(spacing: Theme.spacing.sm) {
            if loading {
                ProgressView().tint(color)
            } else if let icon {
                Image(systemName: icon)
                    .font(.system(size: 20, weight: .semibold))
            }
            Text(loading ? busyLabel : nudge ? "Keep holding to stop" : label)
                .font(.system(size: Theme.typography.body, weight: .bold))
                .lineLimit(1)
        }
        .foregroundStyle(color)
        .frame(width: width)
        .frame(minHeight: 54)
        .padding(.horizontal, Theme.spacing.lg)
    }

    private func beginHold() {
        guard !holding, !mustRelease, !loading, !disabled else { return }
        holding = true
        nudge = false
        Haptics.tap()
        session += 1
        let current = session
        // Monotonic deadline: eligibility is one uninterrupted press of holdMs.
        let start = ContinuousClock.now
        withAnimation(.linear(duration: holdMs / 1000)) {
            progress = 1
        }
        Task {
            try? await Task.sleep(nanoseconds: UInt64(holdMs * 1_000_000))
            await MainActor.run {
                guard holding, session == current else { return }
                let elapsed = start.duration(to: ContinuousClock.now)
                guard elapsed >= .milliseconds(Int(holdMs)) else { return }
                holding = false
                mustRelease = true
                withAnimation(Motion.inPlace()) { progress = 0 }
                Haptics.commit()
                onComplete()
            }
        }
    }

    private func endHold() {
        guard holding else {
            mustRelease = false
            return
        }
        holding = false
        mustRelease = false
        session += 1
        withAnimation(Motion.inPlace()) { progress = 0 }
        showNudge()
    }

    private func cancelHold() {
        mustRelease = false
        guard holding else { return }
        holding = false
        session += 1
        withAnimation(Motion.inPlace()) { progress = 0 }
    }

    private func showNudge() {
        nudge = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            nudge = false
        }
    }
}
