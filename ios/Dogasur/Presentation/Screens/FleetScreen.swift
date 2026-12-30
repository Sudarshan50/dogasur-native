import SwiftUI

/// Admin Fleet: nearby bikes and the ones riders are using, with unlock and lock for
/// each, plus one sweep for everything in range.
struct FleetScreen: View {
    @ObservedObject var store: FleetStore
    let bluetoothStatus: BleAccessStatus
    let blocked: Bool
    let onAllow: () -> Void
    let onBack: () -> Void

    @State private var confirmLockAll = false
    @State private var confirmUnlockAll = false
    @State private var confirmLockBike: FleetBike?

    private var ready: Bool { bluetoothStatus == .ready && !blocked }
    private var inUse: [FleetBike] { store.bikes.filter { $0.inUse && $0.inRange } }
    private var free: [FleetBike] { store.bikes.filter { !$0.inUse && $0.inRange } }
    private var away: [FleetBike] { store.bikes.filter { !$0.inRange } }
    private var nearby: Int { inUse.count + free.count }
    private var problem: Bool { bluetoothStatus == .off || bluetoothStatus == .denied || bluetoothStatus == .unsupported }

    private static let bluetoothCopy: [BleAccessStatus: (title: String, body: String)] = [
        .off: ("Bluetooth is off", "Turn it on to see the Dogasur bikes around you."),
        .denied: ("Bluetooth is blocked", "Allow it in Settings, then come back."),
        .unsupported: ("No Bluetooth here", "This device cannot scan for bikes."),
    ]

    private var subtitle: String? {
        if blocked { return "Stop your ride first" }
        if problem { return FleetScreen.bluetoothCopy[bluetoothStatus]?.title }
        if nearby > 0 { return "\(nearby) nearby · \(inUse.count + away.count) riding" }
        if store.scanning { return nil }
        return "Unlock and lock what is around you"
    }

    var body: some View {
        VStack(spacing: 0) {
            ScreenHeader(
                title: "Fleet",
                subtitle: subtitle,
                large: true,
                leading: { IconButton(icon: "chevron.left", label: "Back", action: onBack) },
                trailing: {
                    if store.scanning && !store.acting {
                        StatusPill(label: "Scanning", tone: .accent, live: true)
                    }
                }
            )

            ScrollView {
                VStack(spacing: Theme.spacing.lg) {
                    if blocked {
                        NoticeView(tone: .warning, text: "Stop it before unlocking or locking other bikes.", title: "A ride is open on this phone")
                    }
                    if problem, let copy = FleetScreen.bluetoothCopy[bluetoothStatus] {
                        NoticeView(tone: .warning, text: copy.body)
                    }
                    if let error = store.error {
                        NoticeView(tone: .problem, text: error)
                    }
                    if let status = store.status {
                        NoticeView(tone: .info, text: status)
                    }
                    if bluetoothStatus == .checking && !blocked {
                        NoticeView(tone: .info, text: "Checking Bluetooth")
                    }

                    if ready && nearby == 0 && away.isEmpty {
                        VStack(spacing: Theme.spacing.sm) {
                            InstrumentDial(mode: .listening(scanning: store.scanning, dimmed: false), size: 200) {
                                ZStack {
                                    Circle()
                                        .fill(Theme.colors.surfaceRaised)
                                        .frame(width: 64, height: 64)
                                    Image(systemName: "antenna.radiowaves.left.and.right")
                                        .font(.system(size: 28))
                                        .foregroundStyle(store.scanning ? Theme.colors.accent : Theme.colors.textSecondary)
                                }
                            } gap: {
                                EmptyView()
                            }
                            Text(store.scanning ? "Looking nearby" : "No Dogasur nearby")
                                .font(.system(size: Theme.typography.heading, weight: .bold))
                                .tracking(-0.4)
                                .foregroundStyle(Theme.colors.textPrimary)
                                .accessibilityAddTraits(.isHeader)
                            Text(store.scanning ? "Bikes show up here the moment they are heard." : "Move closer, then they appear on their own.")
                                .font(.system(size: Theme.typography.body))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: 300)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Theme.spacing.xl)
                    }

                    if ready && (nearby > 0 || !away.isEmpty) {
                        bikeSection(
                            title: "Riding",
                            bikes: inUse,
                            emptyText: "No rider's bike is in range.",
                            onLock: { confirmLockBike = $0 }
                        )
                        bikeSection(
                            title: "Nearby",
                            bikes: free,
                            emptyText: store.scanning ? "Still looking for a free bike." : "No free bike in range.",
                            onLock: { store.lock($0.id) }
                        )
                        if !away.isEmpty {
                            bikeSection(title: "Not in range", bikes: away, emptyText: "", readOnly: true, onLock: { _ in })
                        }
                    }
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.bottom, Theme.spacing.lg)
            }
            .scrollIndicators(.hidden)

            if problem && bluetoothStatus != .unsupported && !blocked {
                DockView {
                    AppButton(
                        label: bluetoothStatus == .denied ? "Open Settings" : "Turn on Bluetooth",
                        icon: bluetoothStatus == .denied ? "gearshape" : "antenna.radiowaves.left.and.right",
                        action: onAllow
                    )
                }
            } else if ready && nearby > 0 {
                DockView {
                    HStack(spacing: Theme.spacing.sm) {
                        AppButton(
                            label: "Lock all \(nearby)",
                            icon: "lock",
                            variant: .dangerTonal,
                            size: .md,
                            disabled: store.acting,
                            accessibilityHint: "Lock all \(nearby) nearby",
                            action: { confirmLockAll = true }
                        )
                        AppButton(
                            label: "Unlock all \(nearby)",
                            icon: "lock.open",
                            size: .md,
                            disabled: store.acting,
                            accessibilityHint: "Unlock all \(nearby) nearby",
                            action: { confirmUnlockAll = true }
                        )
                    }
                }
            }
        }
        .alert("Lock all \(nearby) nearby?", isPresented: $confirmLockAll) {
            Button("Cancel", role: .cancel) {}
            Button("Lock all", role: .destructive, action: store.lockAll)
        } message: {
            Text(inUse.isEmpty ? "" : inUse.count == 1 ? "This ends 1 rider's ride." : "This ends \(inUse.count) riders' rides.")
        }
        .alert("Unlock all \(nearby) nearby?", isPresented: $confirmUnlockAll) {
            Button("Cancel", role: .cancel) {}
            Button("Unlock all", action: store.unlockAll)
        } message: {
            Text("Anyone nearby can ride them.")
        }
        .alert("Lock \(confirmLockBike?.title ?? "")'s Dogasur?", isPresented: Binding(get: { confirmLockBike != nil }, set: { if !$0 { confirmLockBike = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button("Lock", role: .destructive) {
                if let confirmLockBike {
                    store.lock(confirmLockBike.id)
                }
            }
        } message: {
            Text("This ends their ride.")
        }
    }

    private func bikeSection(title: String, bikes: [FleetBike], emptyText: String, readOnly: Bool = false, onLock: @escaping (FleetBike) -> Void) -> some View {
        VStack(alignment: .leading, spacing: Theme.spacing.sm) {
            SectionLabel(title) {
                if !bikes.isEmpty {
                    Text("\(bikes.count)")
                        .font(.system(size: Theme.typography.caption, weight: .bold))
                        .foregroundStyle(Theme.colors.textSecondary)
                }
            }
            if bikes.isEmpty {
                Text(emptyText)
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .padding(.horizontal, Theme.spacing.xs)
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(bikes.enumerated()), id: \.element.id) { index, bike in
                        if index > 0 {
                            ListSeparator(inset: Theme.spacing.md + 44 + Theme.spacing.ms)
                        }
                        BikeRow(
                            bike: bike,
                            busy: store.acting,
                            current: store.actingId == bike.id,
                            readOnly: readOnly,
                            onUnlock: { store.unlock(bike.id) },
                            onLock: { onLock(bike) }
                        )
                    }
                }
                .background(Theme.colors.surface)
                .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
            }
        }
    }
}

private struct BikeRow: View {
    let bike: FleetBike
    let busy: Bool
    let current: Bool
    let readOnly: Bool
    let onUnlock: () -> Void
    let onLock: () -> Void

    private var goodOutcome: Bool {
        bike.outcome == "Unlocked" || bike.outcome == "Locked"
    }

    var body: some View {
        VStack(spacing: Theme.spacing.ms) {
            HStack(spacing: Theme.spacing.ms) {
                if bike.inUse {
                    AvatarView(name: bike.title, size: 44)
                        .opacity(bike.inRange ? 1 : 0.55)
                } else {
                    ZStack {
                        Circle()
                            .fill(Theme.colors.surfaceHigh)
                            .frame(width: 44, height: 44)
                        SignalBars(level: signalLevel(bike.rssi))
                    }
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(bike.title)
                        .font(.system(size: Theme.typography.body, weight: .semibold))
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                    Text(bike.detail)
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
                if let outcome = bike.outcome {
                    StatusPill(label: outcome, tone: goodOutcome ? .accent : .danger)
                } else if current {
                    ProgressView().tint(Theme.colors.accent)
                }
            }
            if bike.inRange && !readOnly {
                HStack(spacing: Theme.spacing.sm) {
                    Spacer()
                    AppButton(label: "Unlock", icon: "lock.open", variant: .tonal, size: .sm, disabled: busy, accessibilityHint: "Unlock \(bike.title)", action: onUnlock)
                        .frame(minWidth: 120)
                    AppButton(label: "Lock", icon: "lock", variant: .tonal, size: .sm, disabled: busy, accessibilityHint: "Lock \(bike.title)", action: onLock)
                        .frame(minWidth: 120)
                }
            }
        }
        .padding(Theme.spacing.md)
    }
}
