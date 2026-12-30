import SwiftUI

struct ScreenHeader<Leading: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    var large = false
    @ViewBuilder var leading: Leading
    @ViewBuilder var trailing: Trailing

    init(title: String, subtitle: String? = nil, large: Bool = false, @ViewBuilder leading: () -> Leading = { EmptyView() }, @ViewBuilder trailing: () -> Trailing = { EmptyView() }) {
        self.title = title
        self.subtitle = subtitle
        self.large = large
        self.leading = leading()
        self.trailing = trailing()
    }

    var body: some View {
        if large {
            VStack(alignment: .leading, spacing: Theme.spacing.md) {
                HStack(spacing: Theme.spacing.sm) {
                    leading
                    Spacer()
                    trailing
                }
                .frame(minHeight: 44)
                VStack(alignment: .leading, spacing: Theme.spacing.xs) {
                    Text(title)
                        .font(.system(size: Theme.typography.display, weight: .bold))
                        .tracking(-0.8)
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .accessibilityAddTraits(.isHeader)
                    if let subtitle {
                        Text(subtitle)
                            .font(.system(size: Theme.typography.label))
                            .foregroundStyle(Theme.colors.textSecondary)
                            .lineLimit(2)
                    }
                }
            }
            .padding(.horizontal, Theme.spacing.lg)
            .padding(.top, Theme.spacing.sm)
            .padding(.bottom, Theme.spacing.md)
        } else {
            HStack(spacing: Theme.spacing.ms) {
                leading
                VStack(alignment: .leading, spacing: 0) {
                    Text(title)
                        .font(.system(size: Theme.typography.heading, weight: .bold))
                        .tracking(-0.4)
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .accessibilityAddTraits(.isHeader)
                    if let subtitle {
                        Text(subtitle)
                            .font(.system(size: Theme.typography.label))
                            .foregroundStyle(Theme.colors.textSecondary)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                trailing
            }
            .frame(minHeight: 64)
            .padding(.horizontal, Theme.spacing.lg)
            .padding(.vertical, Theme.spacing.sm)
        }
    }
}
