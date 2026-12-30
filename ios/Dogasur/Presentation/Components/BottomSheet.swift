import SwiftUI

private let sheetDismissDistance: CGFloat = 96
private let sheetDismissVelocity: CGFloat = 900

/// Bottom sheet (M14): detent physics — 55% detent and a full detent 12pt below the top
/// safe area; grabber 36×4; scrim tap, close button, and a downward drag dismiss it.
struct BottomSheet<Content: View>: View {
    let title: String
    var subtitle: String?
    let onClose: () -> Void
    @ViewBuilder var content: Content

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drag: CGFloat = 0

    var body: some View {
        GeometryReader { geometry in
            let safeTop = geometry.safeAreaInsets.top
            let safeBottom = geometry.safeAreaInsets.bottom
            let fullHeight = geometry.size.height - safeTop - 12
            let detentHeight = min(fullHeight, geometry.size.height * 0.55)
            ZStack(alignment: .bottom) {
                Theme.colors.scrim
                    .ignoresSafeArea()
                    .onTapGesture { onClose() }
                    .accessibilityLabel("Close \(title)")
                VStack(spacing: 0) {
                    Capsule()
                        .fill(Theme.colors.textTertiary)
                        .frame(width: 36, height: 4)
                        .padding(.top, Theme.spacing.sm)
                    HStack(spacing: Theme.spacing.md) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(title)
                                .font(.system(size: Theme.typography.heading, weight: .bold))
                                .tracking(-0.4)
                                .foregroundStyle(Theme.colors.textPrimary)
                                .lineLimit(1)
                                .accessibilityAddTraits(.isHeader)
                            if let subtitle {
                                Text(subtitle)
                                    .font(.system(size: Theme.typography.label))
                                    .foregroundStyle(Theme.colors.textSecondary)
                                    .lineLimit(1)
                            }
                        }
                        Spacer()
                        IconButton(icon: "xmark", label: "Close", action: onClose)
                    }
                    .padding(.horizontal, Theme.spacing.lg)
                    .padding(.top, Theme.spacing.ms)
                    .padding(.bottom, Theme.spacing.sm)
                    ScrollView {
                        VStack(spacing: Theme.spacing.lg) {
                            content
                        }
                        .padding(.horizontal, Theme.spacing.lg)
                        .padding(.top, Theme.spacing.sm)
                        .padding(.bottom, Theme.spacing.md)
                    }
                    .scrollIndicators(.hidden)
                }
                .frame(height: detentHeight + max(0, drag * 0))
                .frame(maxHeight: fullHeight)
                .padding(.bottom, max(safeBottom, Theme.spacing.md))
                .background(Theme.colors.surface)
                .clipShape(RoundedRectangle(cornerRadius: Theme.radii.lg, style: .continuous))
                .overlay(alignment: .top) {
                    RoundedRectangle(cornerRadius: Theme.radii.lg, style: .continuous)
                        .stroke(Theme.colors.border, lineWidth: 0.5)
                }
                .offset(y: max(0, drag))
                .gesture(
                    DragGesture()
                        .onChanged { value in
                            drag = max(0, value.translation.height)
                        }
                        .onEnded { value in
                            let velocity = value.velocity.height
                            if value.translation.height > sheetDismissDistance || velocity > sheetDismissVelocity {
                                onClose()
                            } else {
                                withAnimation(reduceMotion ? Motion.reduced() : Motion.panelSpring(velocity: Motion.cappedPanelVelocity(pointsPerSecond: -velocity, distance: detentHeight))) {
                                    drag = 0
                                }
                            }
                        }
                )
            }
            .ignoresSafeArea(edges: .bottom)
        }
    }
}
