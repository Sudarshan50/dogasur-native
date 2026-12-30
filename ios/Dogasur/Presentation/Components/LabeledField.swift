import SwiftUI

/// Labelled text field with focus/invalid edges and an optional secure-text toggle.
struct LabeledField: View {
    let label: String
    @Binding var value: String
    var secure = false
    var helper: String?
    var invalid = false
    var editable = true
    var contentType: UITextContentType?
    var submitLabel: SubmitLabel = .next
    var autocapitalization: TextInputAutocapitalization = .never
    var onSubmit: (() -> Void)?

    @FocusState private var focused: Bool
    @State private var hidden = true

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.spacing.sm) {
            Text(label)
                .font(.system(size: Theme.typography.label, weight: .semibold))
                .foregroundStyle(Theme.colors.textSecondary)
            HStack(spacing: 0) {
                field
                    .focused($focused)
                    .textContentType(contentType)
                    .submitLabel(submitLabel)
                    .textInputAutocapitalization(autocapitalization)
                    .autocorrectionDisabled()
                    .onSubmit { onSubmit?() }
                    .disabled(!editable)
                    .font(.system(size: Theme.typography.body))
                    .foregroundStyle(Theme.colors.textPrimary)
                    .tint(Theme.colors.accent)
                    .padding(.vertical, Theme.spacing.md)
                    .padding(.leading, Theme.spacing.md)
                if secure {
                    Button {
                        hidden.toggle()
                    } label: {
                        Image(systemName: hidden ? "eye" : "eye.slash")
                            .font(.system(size: 20))
                            .foregroundStyle(Theme.colors.textSecondary)
                            .frame(width: 48, height: 48)
                    }
                    .accessibilityLabel(hidden ? "Show password" : "Hide password")
                }
            }
            .frame(minHeight: 56)
            .background(focused ? Theme.colors.surfaceRaised : Theme.colors.surface)
            .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous)
                    .stroke(invalid ? Theme.colors.danger : focused ? Theme.colors.accent : Theme.colors.outline, lineWidth: 1)
            )
            .opacity(editable ? 1 : 0.6)
            if let helper {
                Text(helper)
                    .font(.system(size: Theme.typography.caption))
                    .foregroundStyle(Theme.colors.textSecondary)
            }
        }
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder
    private var field: some View {
        if secure && hidden {
            SecureField("", text: $value)
                .accessibilityLabel(label)
        } else {
            TextField("", text: $value)
                .accessibilityLabel(label)
        }
    }
}
