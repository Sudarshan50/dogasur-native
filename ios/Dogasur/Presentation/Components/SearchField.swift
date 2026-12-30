import SwiftUI

struct SearchField: View {
    @Binding var value: String
    var placeholder: String
    var accessibilityLabel: String

    @FocusState private var focused: Bool

    var body: some View {
        HStack(spacing: Theme.spacing.sm) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(focused ? Theme.colors.accent : Theme.colors.textSecondary)
            TextField(placeholder, text: $value)
                .focused($focused)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .font(.system(size: Theme.typography.body))
                .foregroundStyle(Theme.colors.textPrimary)
                .tint(Theme.colors.accent)
                .accessibilityLabel(accessibilityLabel)
            if !value.isEmpty {
                Button {
                    value = ""
                } label: {
                    ZStack {
                        Circle()
                            .fill(Theme.colors.textTertiary)
                            .frame(width: 20, height: 20)
                        Image(systemName: "xmark")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundStyle(Theme.colors.background)
                    }
                    .frame(width: 44, height: 44)
                }
                .accessibilityLabel("Clear search")
                .transition(.opacity)
            }
        }
        .padding(.leading, Theme.spacing.md)
        .frame(minHeight: 48)
        .background(focused ? Theme.colors.surfaceRaised : Theme.colors.surface)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.sm, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: Theme.radii.sm, style: .continuous)
                .stroke(focused ? Theme.colors.accent : Theme.colors.hairline, lineWidth: 1)
        )
    }
}
