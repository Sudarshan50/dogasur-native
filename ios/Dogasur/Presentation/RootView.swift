import SwiftUI

/// The stage machine: boot → auth → nearby ↔ ride, plus the account drawer overlay.
/// The routing view directly observes the stores that drive its branches.
struct RootView: View {
    let container: AppContainer
    @ObservedObject private var auth: AuthStore
    @ObservedObject private var ride: RideStore
    @ObservedObject private var bleAccess: BleAccessStore
    @Environment(\.scenePhase) private var scenePhase

    @State private var panelOpen = false
    @State private var bannerReady = true
    @State private var endingPreviousRide = false
    @State private var endRideConfirm = false
    @State private var myRideLog: RideLogStore?
    @State private var adminRideLog: RideLogStore?
    @State private var fleet: FleetStore?
    @State private var endPreviousTarget: RideRecord?
    @State private var fleetObserver: NSObjectProtocol?

    init(container: AppContainer) {
        self.container = container
        _auth = ObservedObject(wrappedValue: container.authStore)
        _ride = ObservedObject(wrappedValue: container.rideStore)
        _bleAccess = ObservedObject(wrappedValue: container.bleAccessStore)
    }

    private var session: Session? { auth.snapshot?.session }
    private var admin: Bool { session?.role == .admin }

    private var stage: String {
        if auth.snapshot == nil || auth.unreadable { return "boot" }
        if session == nil { return "auth" }
        if ride.ride != nil { return "ride" }
        return "nearby"
    }

    private var shownError: String? {
        ride.error ?? container.shareLogsStore.error
    }

    private var noticeText: String? {
        guard let notice = ride.notice else { return nil }
        let selected = ride.nearbyLocks.first(where: { $0.id == ride.selectedId })
        guard selected?.id == notice.deviceId else { return nil }
        return "Ride on \(notice.name) ended"
    }

    private var previousRide: RideRecord? {
        guard ride.ride == nil, bannerReady else { return nil }
        return myRideLog?.log?.active.first
    }

    var body: some View {
        ZStack {
            Theme.colors.background.ignoresSafeArea()
            Group {
                if auth.snapshot == nil {
                    BootScreen()
                } else if auth.unreadable {
                    BootScreen(problem: auth.error ?? "Could not reach Dogasur. Check your connection.", busy: auth.busy, onRetry: auth.retry)
                } else if session == nil {
                    AuthScreen(
                        signupsOpen: auth.snapshot?.signupsOpen ?? false,
                        busy: auth.busy,
                        error: auth.error,
                        onSignIn: auth.signIn,
                        onSignUp: auth.signUp,
                        onClearError: auth.clearError
                    )
                } else if let active = ride.ride {
                    RideScreen(
                        ride: active,
                        stopping: ride.busyKey == "\(active.device.id):lock" || ride.busyKey == "remote-end",
                        unlocking: ride.busyKey == "\(active.device.id):unlock",
                        endingOnServer: ride.busyKey == "\(active.device.id):server-end",
                        error: shownError,
                        onStop: ride.stopRide,
                        onUnlock: ride.unlockAgain,
                        onEndOnServer: { endLocalRideOnServer() },
                        onOpenAccount: { panelOpen = true },
                        telemetry: container.telemetryStore
                    )
                    .transition(.opacity)
                } else {
                    NearbyScreen(
                        bluetoothStatus: bleAccess.status,
                        bluetoothMessage: bleAccess.message,
                        devices: ride.nearbyLocks,
                        selectedId: ride.selectedId,
                        scanning: ride.scanning,
                        nothingFound: ride.nothingFound,
                        busyKey: ride.busyKey,
                        error: shownError,
                        notice: noticeText,
                        previousRide: previousRide,
                        endingPreviousRide: endingPreviousRide,
                        onEndPreviousRide: { endPreviousTarget = $0 },
                        onScan: ride.scanNearbyLocks,
                        onUnlock: ride.unlockNearbyDevice,
                        onSelect: ride.selectLock,
                        onAllow: bleAccess.allow,
                        onOpenAccount: { panelOpen = true }
                    )
                    .transition(.opacity)
                }
            }
            .animation(Motion.entrance(Motion.large), value: stage)

            if panelOpen, let session {
                AccountPanelScreen(
                    session: session,
                    accounts: auth.snapshot?.accounts ?? [],
                    signupsOpen: auth.snapshot?.signupsOpen ?? false,
                    busy: auth.busy,
                    rideActive: ride.ride != nil,
                    error: auth.error,
                    onClose: {
                        auth.clearError()
                        panelOpen = false
                    },
                    onSignups: auth.setSignupsOpen,
                    onBan: auth.setBanned,
                    onDelete: auth.deleteAccount,
                    onRefreshAccounts: auth.retry,
                    onSignOut: {
                        guard ride.ride == nil else { return }
                        panelOpen = false
                        auth.signOut()
                    },
                    myRides: myRideLog ?? container.makeRideLogStore(mine: true),
                    rides: admin ? adminRideLog : nil,
                    fleet: admin ? fleet : nil,
                    bluetoothStatus: bleAccess.status,
                    onAllowBluetooth: bleAccess.allow,
                    sharingLogs: container.shareLogsStore.sharing,
                    onShareLogs: container.shareLogsStore.share,
                    logSharePassword: AppConfig.logSharePassword,
                    onEndLocalRideOnServer: endLocalRideOnServerAsync,
                    isLocalRide: ride.isActiveRide
                )
                .transition(.opacity)
                .zIndex(1)
            }
        }
        .animation(Motion.entrance(Motion.large), value: panelOpen)
        .sheet(item: shareItemBinding) { item in
            ActivityShareSheet(items: [item.url])
        }
        .alert("Could not end the ride", isPresented: $endPreviousFailed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Check your connection and try again.")
        }
        .alert("End previous ride on server?", isPresented: Binding(get: { endPreviousTarget != nil }, set: { if !$0 { endPreviousTarget = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button("End on server", role: .destructive) {
                if let endPreviousTarget {
                    endPreviousRideOnServer(endPreviousTarget)
                }
            }
        } message: {
            if let endPreviousTarget {
                Text("Your ride on \(endPreviousTarget.deviceName) (started \(formatClock(endPreviousTarget.startedAt))) is still open on the server. Use this only if you are away from the bike and it is already turned off. No Bluetooth lock command will be sent.")
            }
        }
        .alert("End ride on \(ride.ride?.name ?? "")?", isPresented: $endRideConfirm) {
            Button("Keep riding", role: .cancel) {}
            Button("End ride", role: .destructive, action: ride.stopRide)
        }
        .onOpenURL { url in
            // STOP action on the system surface deep-links here; confirm first.
            if url.absoluteString.hasSuffix("ride/end-confirm"), ride.ride != nil {
                endRideConfirm = true
            }
        }
        .onAppear {
            auth.restoreOnLaunch()
            bleAccess.prepare()
            setupRideLogs()
        }
        .onChange(of: scenePhase) { phase in
            let active = phase == .active
            Task {
                await container.engine.setAppActive(active)
            }
            if active {
                bleAccess.recheckOnForeground()
                if ride.ride != nil {
                    Task {
                        await container.engine.nudgeKeepAlive("app foreground")
                    }
                }
                myRideLog?.refresh()
            }
        }
        .onChange(of: session?.id) { _ in
            setupRideLogs()
        }
        .onChange(of: panelOpen) { open in
            updateAdminStores(open: open)
        }
        .onChange(of: ride.ride != nil) { hasRide in
            if hasRide {
                bannerReady = false
            } else {
                // Wait briefly for the background stop report to land before checking
                // whether an open ride is still left on the server.
                DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                    myRideLog?.refresh()
                    bannerReady = true
                }
            }
        }
    }

    // MARK: - wiring

    @State private var endPreviousFailed = false

    private struct ShareItem: Identifiable {
        let url: URL

        var id: String { url.absoluteString }
    }

    private func setupRideLogs() {
        guard session != nil else {
            myRideLog = nil
            adminRideLog = nil
            fleet = nil
            return
        }
        if myRideLog == nil {
            let store = container.makeRideLogStore(mine: true)
            myRideLog = store
        }
        myRideLog?.setEnabled(true, poll: panelOpen)
        if fleetObserver == nil {
            fleetObserver = NotificationCenter.default.addObserver(forName: .fleetDidEndRide, object: nil, queue: .main) { _ in
                Task { @MainActor in
                    adminRideLog?.refresh()
                }
            }
        }
        updateAdminStores(open: panelOpen)
    }

    private func updateAdminStores(open: Bool) {
        guard admin, open else {
            adminRideLog?.setEnabled(false)
            fleet?.setScan(false, active: [], ownRide: nil)
            return
        }
        if adminRideLog == nil {
            adminRideLog = container.makeRideLogStore(mine: false)
        }
        adminRideLog?.setEnabled(true)
        if fleet == nil {
            fleet = container.makeFleetStore()
        }
        fleet?.setScan(
            bleAccess.status == .ready && !ride.scanning && ride.busyKey == nil,
            active: adminRideLog?.log?.active ?? [],
            ownRide: ride.ride.map { ($0.device.id, $0.name) }
        )
    }

    private func endLocalRideOnServer() {
        Task {
            try? await endLocalRideOnServerAsync()
        }
    }

    private func endLocalRideOnServerAsync() async throws {
        try await ride.endRideOnServer()
        myRideLog?.refresh()
        adminRideLog?.refresh()
    }

    private func endPreviousRideOnServer(_ openRide: RideRecord) {
        endingPreviousRide = true
        Task {
            defer { endingPreviousRide = false }
            do {
                try await myRideLog?.endRide(openRide.id)
                adminRideLog?.refresh()
            } catch {
                endPreviousFailed = true
            }
        }
    }

    private var shareItemBinding: Binding<ShareItem?> {
        Binding(
            get: { container.shareLogsStore.shareURL.map(ShareItem.init(url:)) },
            set: { _ in container.shareLogsStore.shareURL = nil }
        )
    }
}
