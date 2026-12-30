import SwiftUI

/// Admin Users: manage riders and the sign-up switch.
struct UsersScreen: View {
    let riders: [PublicAccount]
    let signupsOpen: Bool
    let busy: Bool
    let error: String?
    let onBack: () -> Void
    let onRefresh: () -> Void
    let onSignups: (Bool) -> Void
    let onBan: (String, Bool) -> Void
    let onDelete: (String) -> Void

    enum UserFilter: String {
        case all, active, banned
    }

    @State private var filter: UserFilter = .all
    @State private var query = ""
    @State private var openId: String?
    @State private var confirmId: String?
    @State private var banTarget: PublicAccount?

    private static let searchAfter = 5

    private var bannedCount: Int { riders.filter(\.banned).count }
    private var activeCount: Int { riders.count - bannedCount }

    private var shown: [PublicAccount] {
        let needle = query.trimmingCharacters(in: .whitespaces).lowercased()
        return riders
            .filter { account in
                switch filter {
                case .all: return true
                case .banned: return account.banned
                case .active: return !account.banned
                }
            }
            .filter { account in
                needle.isEmpty || account.name.lowercased().contains(needle) || account.id.lowercased().contains(needle)
            }
            .sorted { $0.name.localizedCompare($1.name) == .orderedAscending }
    }

    private var emptyTitle: String {
        if riders.isEmpty { return "No riders yet" }
        if !query.trimmingCharacters(in: .whitespaces).isEmpty { return "No one matches that" }
        return filter == .banned ? "No banned riders" : "No active riders"
    }

    var body: some View {
        VStack(spacing: 0) {
            ScreenHeader(
                title: "Users",
                large: true,
                leading: { IconButton(icon: "chevron.left", label: "Back", action: onBack) },
                trailing: {}
            )
            ScrollView {
                VStack(spacing: Theme.spacing.lg) {
                    if let error {
                        NoticeView(tone: .problem, text: error)
                    }

                    ListGroup {
                        ListRow(
                            title: "New accounts",
                            subtitle: signupsOpen ? "Open to anyone" : "Closed",
                            icon: "person.badge.plus",
                            disabled: busy,
                            trailing: {
                                Toggle("", isOn: Binding(get: { signupsOpen }, set: { onSignups($0) }))
                                    .labelsHidden()
                                    .tint(Theme.colors.accent)
                                    .disabled(busy)
                                    .accessibilityLabel("New accounts, \(signupsOpen ? "on" : "off")")
                            }
                        )
                    }

                    if !riders.isEmpty {
                        SegmentedControl(
                            segments: [
                                Segment(key: UserFilter.all.rawValue, label: "All \(riders.count)"),
                                Segment(key: UserFilter.active.rawValue, label: "Active \(activeCount)"),
                                Segment(key: UserFilter.banned.rawValue, label: "Banned \(bannedCount)"),
                            ],
                            value: Binding(get: { filter.rawValue }, set: { filter = UserFilter(rawValue: $0) ?? .all })
                        )
                    }

                    if riders.count > UsersScreen.searchAfter {
                        SearchField(value: $query, placeholder: "Search name or id", accessibilityLabel: "Search users")
                    }

                    if shown.isEmpty {
                        VStack(spacing: Theme.spacing.sm) {
                            ZStack {
                                Circle()
                                    .fill(Theme.colors.surfaceRaised)
                                    .frame(width: 64, height: 64)
                                Image(systemName: "person.2")
                                    .font(.system(size: 28))
                                    .foregroundStyle(Theme.colors.textSecondary)
                            }
                            .padding(.bottom, Theme.spacing.sm)
                            Text(emptyTitle)
                                .font(.system(size: Theme.typography.heading, weight: .bold))
                                .tracking(-0.4)
                                .foregroundStyle(Theme.colors.textPrimary)
                                .accessibilityAddTraits(.isHeader)
                            Text(riders.isEmpty
                                ? signupsOpen ? "Riders show up here once they create an id." : "Turn on new accounts when you want people to join."
                                : "Try another filter.")
                                .font(.system(size: Theme.typography.body))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: 300)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Theme.spacing.xxl)
                    } else {
                        VStack(spacing: 0) {
                            ForEach(Array(shown.enumerated()), id: \.element.id) { index, account in
                                if index > 0 {
                                    ListSeparator(inset: Theme.spacing.md + 44 + Theme.spacing.ms)
                                }
                                UserRow(
                                    account: account,
                                    open: openId == account.id,
                                    confirming: confirmId == account.id,
                                    busy: busy,
                                    onToggle: {
                                        confirmId = nil
                                        openId = openId == account.id ? nil : account.id
                                    },
                                    onBan: { banTarget = account },
                                    onAskDelete: { confirmId = account.id },
                                    onCancelDelete: { confirmId = nil },
                                    onDelete: {
                                        confirmId = nil
                                        openId = nil
                                        onDelete(account.id)
                                    }
                                )
                            }
                        }
                        .background(Theme.colors.surface)
                        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
                    }
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.bottom, Theme.spacing.lg)
            }
            .scrollIndicators(.hidden)
            .refreshable { onRefresh() }
        }
        .onAppear { onRefresh() }
        .alert("Ban \(banTarget?.name ?? "")?", isPresented: Binding(get: { banTarget != nil }, set: { if !$0 { banTarget = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button("Ban", role: .destructive) {
                if let banTarget {
                    onBan(banTarget.id, true)
                }
            }
        } message: {
            Text("They can no longer sign in or ride.")
        }
    }
}

private struct UserRow: View {
    let account: PublicAccount
    let open: Bool
    let confirming: Bool
    let busy: Bool
    let onToggle: () -> Void
    let onBan: () -> Void
    let onAskDelete: () -> Void
    let onCancelDelete: () -> Void
    let onDelete: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            Button(action: {
                Haptics.select()
                onToggle()
            }) {
                HStack(spacing: Theme.spacing.ms) {
                    AvatarView(name: account.name, size: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(account.name)
                            .font(.system(size: Theme.typography.body, weight: .semibold))
                            .foregroundStyle(account.banned ? Theme.colors.textSecondary : Theme.colors.textPrimary)
                            .lineLimit(1)
                        Text(account.id)
                            .font(.system(size: Theme.typography.label))
                            .foregroundStyle(Theme.colors.textSecondary)
                            .lineLimit(1)
                    }
                    Spacer()
                    if account.banned {
                        StatusPill(label: "Banned", tone: .danger)
                    }
                    Image(systemName: "chevron.right")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(Theme.colors.textTertiary)
                        .rotationEffect(.degrees(open ? 90 : 0))
                }
                .padding(.horizontal, Theme.spacing.md)
                .padding(.vertical, Theme.spacing.ms)
                .frame(minHeight: 72)
                .contentShape(Rectangle())
            }
            .buttonStyle(CardPressStyle())
            .accessibilityLabel("\(account.name), \(account.id), \(account.banned ? "banned" : "active")")
            .accessibilityHint(open ? "Hides actions" : "Shows actions")

            if open {
                VStack(spacing: Theme.spacing.ms) {
                    if confirming {
                        VStack(alignment: .leading, spacing: Theme.spacing.xs) {
                            Text("Delete \(account.name)?")
                                .font(.system(size: Theme.typography.body, weight: .semibold))
                                .foregroundStyle(Theme.colors.textPrimary)
                            Text("This id and its sign-ins are removed permanently.")
                                .font(.system(size: Theme.typography.label))
                                .foregroundStyle(Theme.colors.textSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        HStack(spacing: Theme.spacing.sm) {
                            AppButton(label: "Keep account", variant: .tonal, size: .sm, disabled: busy, action: onCancelDelete)
                            AppButton(label: "Delete", icon: "trash", variant: .danger, size: .sm, disabled: busy, accessibilityHint: "Delete \(account.name) for good", action: onDelete)
                        }
                    } else {
                        HStack(spacing: Theme.spacing.sm) {
                            AppButton(
                                label: account.banned ? "Unban" : "Ban",
                                icon: account.banned ? "checkmark.shield" : "nosign",
                                variant: .tonal,
                                size: .sm,
                                disabled: busy,
                                accessibilityHint: "\(account.banned ? "Unban" : "Ban") \(account.name)",
                                action: onBan
                            )
                            AppButton(label: "Delete", icon: "trash", variant: .dangerTonal, size: .sm, disabled: busy, accessibilityHint: "Delete \(account.name)", action: onAskDelete)
                        }
                    }
                }
                .padding(.horizontal, Theme.spacing.md)
                .padding(.bottom, Theme.spacing.md)
                .transition(.opacity)
            }
        }
        .animation(Motion.inPlace(Motion.fast), value: open)
    }
}
