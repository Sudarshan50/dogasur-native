import SwiftUI

/// A true 44pt circle with a filled surface so it never reads as a floating glyph.
struct IconButton: View {
    let icon: String
    let label: String
    var hint: String?
    var loading = false
    var disabled = false
    let action: () -> Void

    @State private var pressed = false

    var body: some View {
        Button(action: {
            Haptics.tap()
            action()
        }) {
            ZStack {
                if loading {
                    ProgressView()
                        .tint(Theme.colors.textPrimary)
                } else {
                    Image(systemName: icon)
                        .font(.system(size: 20, weight: .medium))
                        .foregroundStyle(Theme.colors.textPrimary)
                }
            }
            .frame(width: 44, height: 44)
            .background(Theme.colors.surfaceRaised)
            .clipShape(Circle())
            .overlay(Circle().stroke(Theme.colors.border, lineWidth: 0.5))
            .opacity(disabled ? 0.4 : 1)
            .scaleEffect(pressed ? 0.94 : 1)
        }
        .buttonStyle(PressFeedbackStyle(pressed: $pressed, scale: 0.94))
        .disabled(disabled || loading)
        .accessibilityLabel(label)
        .accessibilityHint(hint ?? "")
    }
}
