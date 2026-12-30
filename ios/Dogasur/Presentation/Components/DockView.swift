import SwiftUI

/// Bottom action bar in the thumb zone, clear of the home indicator.
struct DockView<Content: View>: View {
    @ViewBuilder var content: Content

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        VStack(spacing: Theme.spacing.sm) {
            content
        }
        .padding(.horizontal, Theme.spacing.lg)
        .padding(.top, Theme.spacing.ms)
        .padding(.bottom, Theme.spacing.md)
        .background(Theme.colors.background)
        .overlay(alignment: .top) {
            Rectangle()
                .fill(Theme.colors.hairline)
                .frame(height: 0.5)
        }
    }
}
