import SwiftUI

/// The account drawer (M17 pull physics): leading-edge panel min(360, .86w), quiet index,
/// sign-out last (disabled while riding). Admins get Users, Rides, and Fleet; everyone
/// sees My rides and Share logs.
struct AccountPanelScreen: View {
    let session: Session
    let accounts: [PublicAccount]
    let signupsOpen: Bool
    let busy: Bool
    let rideActive: Bool
    let error: String?
    let onClose: () -> Void
    let onSignups: (Bool) -> Void
    let onBan: (String, Bool) -> Void
    let onDelete: (String) -> Void
    let onRefreshAccounts: () -> Void
    let onSignOut: () -> Void

    @ObservedObject var myRides: RideLogStore
    var rides: RideLogStore?
    var fleet: FleetStore?
    var bluetoothStatus: BleAccessStatus = .ready
    var onAllowBluetooth: (() -> Void)?
    var sharingLogs = false
    var onShareLogs: (() -> Void)?
    var logSharePassword = ""
    var onEndLocalRideOnServer: (() async throws -> Void)?
    var isLocalRide: ((RideRecord) -> Bool)?

    enum Page {
        case portal, users, rides, fleet, myRides
    }

    @State private var page: Page = .portal
    @State private var shareGate = false
    @State private var drag: CGFloat = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var admin: Bool { session.role == .admin }
    private var riders: [PublicAccount] { accounts.filter { $0.role == .user } }

    var body: some View {
        GeometryReader { geometry in
            let panelWidth = min(360, geometry.size.width * 0.86)
            ZStack(alignment: .leading) {
                Theme.colors.scrim
                    .ignoresSafeArea()
                    .onTapGesture { close() }
                    .accessibilityLabel("Close menu")
                if page == .portal {
                    portalMenu
                        .frame(width: panelWidth)
                        .background(Theme.colors.background)
                        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.lg, style: .continuous))
                        .overlay(alignment: .trailing) {
                            Rectangle().fill(Theme.colors.border).frame(width: 0.5)
                        }
                        .offset(x: drag)
                        .gesture(swipeClose)
                        .transition(.move(edge: .leading).combined(with: .opacity))
                } else {
                    subPage
                        .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
        }
        .overlay {
            if shareGate {
                ShareLogsSheet(
                    password: logSharePassword,
                    sharing: sharingLogs,
                    onClose: { shareGate = false },
                    onGranted: {
                        shareGate = false
                        DispatchQueue.main.asyncAfter(deadline: .now() + Motion.large) {
                            onShareLogs?()
                        }
                    }
                )
                .transition(.opacity)
            }
        }
        .animation(reduceMotion ? Motion.reduced() : Motion.entrance(Motion.large), value: page)
        .animation(reduceMotion ? Motion.reduced() : Motion.entrance(Motion.large), value: shareGate)
    }

    private func close() {
        page = .portal
        onClose()
    }

    private var swipeClose: some Gesture {
        DragGesture()
            .onChanged { value in
                drag = min(0, value.translation.width)
            }
            .onEnded { value in
                if value.translation.width < -80 || value.velocity.width < -800 {
                    close()
                } else {
                    withAnimation(reduceMotion ? Motion.reduced() : Motion.panelSpring(velocity: Motion.cappedPanelVelocity(pointsPerSecond: value.velocity.width, distance: 360))) {
                        drag = 0
                    }
                }
            }
    }

    // MARK: - portal

    private var portalMenu: some View {
        VStack(spacing: 0) {
            HStack(spacing: Theme.spacing.ms) {
                BrandMark(size: 36)
                Text("Dogasur")
                    .font(.system(size: Theme.typography.body, weight: .semibold))
                    .foregroundStyle(Theme.colors.textPrimary)
                Spacer()
                IconButton(icon: "xmark", label: "Close menu", action: close)
            }
            .frame(minHeight: 48)
            .padding(.horizontal, Theme.spacing.lg)
            .padding(.bottom, Theme.spacing.md)

            ScrollView {
                VStack(spacing: Theme.spacing.lg) {
                    HStack(spacing: Theme.spacing.ms) {
                        AvatarView(name: session.name, size: 52)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(session.name)
                                .font(.system(size: Theme.typography.heading, weight: .bold))
                                .tracking(-0.3)
                                .foregroundStyle(Theme.colors.textPrimary)
                                .lineLimit(1)
                            Text(session.id)
                                .font(.system(size: Theme.typography.label))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .lineLimit(1)
                        }
                        Spacer()
                        StatusPill(label: admin ? "Admin" : "Rider")
                    }
                    .padding(Theme.spacing.md)
                    .background(Theme.colors.surface)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(session.name), \(session.id), \(admin ? "Admin" : "Rider")")

                    if let error {
                        NoticeView(tone: .problem, text: error)
                    }

                    ListGroup(inset: listIconRowInset) {
                        ListRow(
                            title: "My rides",
                            subtitle: myRidesMeta,
                            icon: "bicycle",
                            iconTone: myActive > 0 ? .accent : .neutral,
                            chevron: true,
                            action: { page = .myRides },
                            trailing: {
                                if myActive > 0 {
                                    LiveDot()
                                }
                            }
                        )
                    }

                    if admin {
                        ListGroup(title: "Admin", inset: listIconRowInset) {
                            ListRow(title: "Users", subtitle: usersMeta, icon: "person.2", chevron: true, action: { page = .users })
                            if rides != nil {
                                ListSeparator(inset: listIconRowInset)
                                ListRow(
                                    title: "Rides",
                                    subtitle: ridesMeta,
                                    icon: "clock.arrow.circlepath",
                                    iconTone: ridingNow > 0 ? .accent : .neutral,
                                    chevron: true,
                                    action: { page = .rides },
                                    trailing: {
                                        if ridingNow > 0 {
                                            LiveDot()
                                        }
                                    }
                                )
                            }
                            if fleet != nil {
                                ListSeparator(inset: listIconRowInset)
                                ListRow(title: "Fleet", subtitle: fleetMeta, icon: "antenna.radiowaves.left.and.right", chevron: true, action: { page = .fleet })
                            }
                            ListSeparator(inset: listIconRowInset)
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
                    }

                    if onShareLogs != nil {
                        ListGroup(title: "Support", inset: listIconRowInset) {
                            ListRow(
                                title: "Share logs",
                                subtitle: "Send the Bluetooth log to support",
                                icon: "square.and.arrow.up",
                                loading: sharingLogs,
                                action: { shareGate = true }
                            )
                        }
                    }

                    VStack(spacing: Theme.spacing.ms) {
                        ListGroup {
                            ListRow(
                                title: "Sign out",
                                subtitle: rideActive ? "Stop the ride before signing out" : nil,
                                icon: "door.left.hand.open",
                                destructive: true,
                                disabled: busy || rideActive,
                                action: onSignOut
                            )
                        }
                        Text("Dogasur v\(AppConfig.clientVersion) · Stable")
                            .font(.system(size: Theme.typography.caption))
                            .foregroundStyle(Theme.colors.textTertiary)
                            .frame(maxWidth: .infinity)
                    }
                    .padding(.top, Theme.spacing.xxl - Theme.spacing.lg)
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.bottom, Theme.spacing.lg)
            }
            .scrollIndicators(.hidden)
        }
        .padding(.top, Theme.spacing.sm)
    }

    private var usersMeta: String {
        let banned = riders.filter(\.banned).count
        return "\(riders.count) rider\(riders.count == 1 ? "" : "s")\(banned > 0 ? " · \(banned) banned" : "")"
    }

    private var ridingNow: Int { rides?.log?.active.count ?? 0 }

    private var ridesMeta: String {
        guard rides != nil else { return "" }
        return ridingNow == 0 ? "No one riding now" : "\(ridingNow) riding now"
    }

    private var fleetMeta: String {
        guard let fleet else { return "" }
        if rideActive { return "Stop your ride first" }
        if fleet.nearbyCount > 0 { return "\(fleet.nearbyCount) nearby" }
        return fleet.scanning ? "Looking nearby" : "Unlock and lock nearby"
    }

    private var myActive: Int { myRides.log?.active.count ?? 0 }

    private var myRidesMeta: String {
        let total = myActive + (myRides.log?.history.count ?? 0)
        if myActive > 0 { return "Riding now" }
        if total > 0 { return "\(total) ride\(total == 1 ? "" : "s")" }
        return "Your rides, past and present"
    }

    // MARK: - subpages

    @ViewBuilder
    private var subPage: some View {
        VStack(spacing: 0) {
            switch page {
            case .users:
                UsersScreen(
                    riders: riders,
                    signupsOpen: signupsOpen,
                    busy: busy,
                    error: error,
                    onBack: { page = .portal },
                    onRefresh: onRefreshAccounts,
                    onSignups: onSignups,
                    onBan: onBan,
                    onDelete: onDelete
                )
            case .rides:
                if let rides {
                    RidesScreen(
                        store: rides,
                        title: "Rides",
                        endRideLabel: "End ride",
                        onBack: { page = .portal },
                        onEndRide: { ride in
                            Task {
                                try? await rides.endRide(ride.id)
                            }
                        }
                    )
                }
            case .myRides:
                RidesScreen(
                    store: myRides,
                    title: "My rides",
                    endRideLabel: "End on server",
                    onBack: { page = .portal },
                    onEndRide: { ride in
                        Task {
                            if rideActive, let isLocalRide, isLocalRide(ride), let onEndLocalRideOnServer {
                                try? await onEndLocalRideOnServer()
                                myRides.refresh()
                            } else {
                                try? await myRides.endRide(ride.id)
                            }
                        }
                    }
                )
            case .fleet:
                if let fleet {
                    FleetScreen(
                        store: fleet,
                        bluetoothStatus: bluetoothStatus,
                        blocked: rideActive,
                        onAllow: { onAllowBluetooth?() },
                        onBack: { page = .portal }
                    )
                }
            case .portal:
                EmptyView()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.colors.background)
    }
}

/// Asks for the support password before the Bluetooth log can leave the phone.
struct ShareLogsSheet: View {
    let password: String
    let sharing: Bool
    let onClose: () -> Void
    let onGranted: () -> Void

    @State private var draft = ""
    @State private var wrong = false

    var body: some View {
        BottomSheet(title: "Share logs", subtitle: "Enter the support password", onClose: onClose) {
            LabeledField(
                label: "Password",
                value: $draft,
                secure: true,
                helper: wrong ? nil : "Asked before the Bluetooth log leaves this phone.",
                invalid: wrong,
                editable: !sharing,
                contentType: .password,
                submitLabel: .done,
                onSubmit: submit
            )
            .onChange(of: draft) { _ in
                if wrong { wrong = false }
            }
            if wrong {
                NoticeView(tone: .problem, text: "That password is not right.")
            }
            AppButton(
                label: "Share logs",
                loading: sharing,
                disabled: draft.isEmpty,
                accessibilityHint: "Checks the password, then opens the share sheet",
                action: submit
            )
        }
    }

    private func submit() {
        guard !draft.isEmpty, !sharing else { return }
        guard draft == password else {
            wrong = true
            return
        }
        onGranted()
    }
}
