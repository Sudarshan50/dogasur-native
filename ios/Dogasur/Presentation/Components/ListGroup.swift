import SwiftUI

enum ListIconTone {
    case neutral, accent, danger, disabled

    var background: Color {
        switch self {
        case .neutral, .disabled: return Theme.colors.surfaceHigh
        case .accent: return Theme.colors.accentSoft
        case .danger: return Theme.colors.dangerSoft
        }
    }

    var color: Color {
        switch self {
        case .neutral: return Theme.colors.textPrimary
        case .accent: return Theme.colors.accent
        case .danger: return Theme.colors.danger
        case .disabled: return Theme.colors.textTertiary
        }
    }
}

enum ListValueTone {
    case `default`, warning, danger

    var color: Color {
        switch self {
        case .default: return Theme.colors.textPrimary
        case .warning: return Theme.colors.warning
        case .danger: return Theme.colors.danger
        }
    }
}

struct SectionLabel<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: Trailing

    init(_ title: String, @ViewBuilder trailing: () -> Trailing = { EmptyView() }) {
        self.title = title
        self.trailing = trailing()
    }

    var body: some View {
        HStack {
            Text(title.uppercased())
                .font(.system(size: Theme.typography.caption, weight: .bold))
                .tracking(0.8)
                .foregroundStyle(Theme.colors.textSecondary)
                .accessibilityAddTraits(.isHeader)
            Spacer()
            trailing
        }
        .frame(minHeight: 24)
        .padding(.horizontal, Theme.spacing.xs)
    }
}

/// A rounded card of rows separated by inset hairlines.
struct ListGroup<Content: View>: View {
    var title: String?
    /// Left inset of the hairlines so they start where the row text starts.
    var inset: CGFloat = Theme.spacing.md
    @ViewBuilder var content: Content

    init(title: String? = nil, inset: CGFloat = Theme.spacing.md, @ViewBuilder content: () -> Content) {
        self.title = title
        self.inset = inset
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.spacing.sm) {
            if let title {
                SectionLabel(title)
            }
            VStack(spacing: 0) {
                content
            }
            .background(Theme.colors.surface)
            .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
        }
    }
}

struct ListSeparator: View {
    var inset: CGFloat = Theme.spacing.md

    var body: some View {
        Rectangle()
            .fill(Theme.colors.border)
            .frame(height: 0.5)
            .padding(.leading, inset)
    }
}

/// Separator inset that lines the hairline up with the title of a row that has a leading icon.
let listIconRowInset = Theme.spacing.md + 32 + Theme.spacing.ms

struct ListRow<Trailing: View>: View {
    let title: String
    var subtitle: String?
    var icon: String?
    var iconTone: ListIconTone = .neutral
    var value: String?
    var valueTone: ListValueTone = .default
    var destructive = false
    var loading = false
    var disabled = false
    var chevron = false
    var action: (() -> Void)?
    @ViewBuilder var trailing: Trailing

    init(
        title: String,
        subtitle: String? = nil,
        icon: String? = nil,
        iconTone: ListIconTone = .neutral,
        value: String? = nil,
        valueTone: ListValueTone = .default,
        destructive: Bool = false,
        loading: Bool = false,
        disabled: Bool = false,
        chevron: Bool = false,
        action: (() -> Void)? = nil,
        @ViewBuilder trailing: () -> Trailing = { EmptyView() }
    ) {
        self.title = title
        self.subtitle = subtitle
        self.icon = icon
        self.iconTone = iconTone
        self.value = value
        self.valueTone = valueTone
        self.destructive = destructive
        self.loading = loading
        self.disabled = disabled
        self.chevron = chevron
        self.action = action
        self.trailing = trailing()
    }

    private var tone: ListIconTone {
        if disabled { return .disabled }
        return destructive ? .danger : iconTone
    }

    var body: some View {
        let row = HStack(spacing: Theme.spacing.ms) {
            if let icon {
                ZStack {
                    RoundedRectangle(cornerRadius: Theme.radii.sm, style: .continuous)
                        .fill(tone.background)
                        .frame(width: 32, height: 32)
                    Image(systemName: icon)
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(tone.color)
                }
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: Theme.typography.body, weight: .medium))
                    .foregroundStyle(destructive ? Theme.colors.danger : disabled ? Theme.colors.textTertiary : value != nil ? Theme.colors.textSecondary : Theme.colors.textPrimary)
                    .lineLimit(1)
                if let subtitle {
                    Text(subtitle)
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: Theme.spacing.sm)
            if let value {
                Text(value)
                    .font(.telemetry(Theme.typography.body, weight: .semibold))
                    .foregroundStyle(valueTone.color)
                    .lineLimit(1)
            }
            trailing
            if loading {
                ProgressView()
                    .tint(Theme.colors.textSecondary)
            } else if chevron {
                Image(systemName: "chevron.right")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Theme.colors.textTertiary)
            }
        }
        .padding(.horizontal, Theme.spacing.md)
        .padding(.vertical, Theme.spacing.ms)
        .frame(minHeight: 56)
        .contentShape(Rectangle())

        if let action, !disabled, !loading {
            Button {
                Haptics.tap()
                action()
            } label: {
                row
            }
            .buttonStyle(.plain)
            .accessibilityHint(subtitle ?? "")
        } else {
            row
                .accessibilityElement(children: .combine)
        }
    }
}
