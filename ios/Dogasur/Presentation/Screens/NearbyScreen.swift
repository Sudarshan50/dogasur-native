import SwiftUI

/// The Nearby listening dial. States: ready / permission / checking / empty /
/// none-selected / bt-off / denied / unsupported.
struct NearbyScreen: View {
    let bluetoothStatus: BleAccessStatus
    let bluetoothMessage: String?
    let devices: [BleDevice]
    let selectedId: String?
    let scanning: Bool
    let nothingFound: Bool
    let busyKey: String?
    let error: String?
    let notice: String?
    let previousRide: RideRecord?
    let endingPreviousRide: Bool
    let onEndPreviousRide: (RideRecord) -> Void
    let onScan: () -> Void
    let onUnlock: (BleDevice) -> Void
    let onSelect: (String) -> Void
    let onAllow: () -> Void
    let onOpenAccount: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var scanNonce = 0
    @State private var miniaturized = false

    private var bluetoothReady: Bool { bluetoothStatus == .ready }
    private var selected: BleDevice? { devices.first(where: { $0.id == selectedId }) }
    private var actionBusy: Bool { busyKey != nil }
    private var hasList: Bool { bluetoothReady && !devices.isEmpty }
    private var openBusy: Bool { selected != nil && busyKey == "\(selected!.id):unlock" }

    private var emptyTitle: String {
        if !bluetoothReady {
            switch bluetoothStatus {
            case .checking: return "Checking Bluetooth"
            case .off: return "Bluetooth is off"
            case .unsupported: return "Bluetooth is unavailable"
            default: return "Bluetooth is blocked"
            }
        }
        if scanning { return "Looking nearby" }
        return nothingFound ? "Nothing nearby" : "Find a Dogasur"
    }

    private var emptyBody: String {
        if !bluetoothReady {
            if bluetoothStatus == .checking { return "Waiting for the radio." }
            return bluetoothMessage ?? "Turn Bluetooth on to scan."
        }
        if scanning { return "Stay close. Each Dogasur shows up the moment it is heard." }
        return nothingFound
            ? "Move closer to a Dogasur and scan again."
            : "Stand next to one, scan, then unlock to start your ride."
    }

    private var scanLabel: String {
        scanning ? "Scanning nearby" : nothingFound ? "Scan again" : "Scan nearby"
    }

    var body: some View {
        VStack(spacing: 0) {
            ScreenHeader(
                title: "Dogasur",
                leading: {
                    IconButton(icon: "line.3.horizontal", label: "Open menu", hint: "Opens your account, ride history and admin tools", action: onOpenAccount)
                },
                trailing: {
                    if scanning {
                        StatusPill(label: "Scanning", tone: .accent, live: true)
                    }
                }
            )

            if let previousRide {
                PreviousRideBanner(ride: previousRide, ending: endingPreviousRide, onEnd: { onEndPreviousRide(previousRide) })
            }

            if hasList {
                listView
            } else {
                emptyView
            }
        }
        .background(Theme.colors.background)
        .onChange(of: scanning) { isScanning in
            if isScanning { scanNonce += 1 }
        }
        .onChange(of: devices.isEmpty) { isEmpty in
            // M05: the first bike miniaturizes the dial into the section header.
            if !isEmpty, !miniaturized {
                withAnimation(reduceMotion ? Motion.reduced() : Motion.entrance(Motion.large)) {
                    miniaturized = true
                }
                Haptics.success()
            } else if isEmpty {
                miniaturized = false
            }
        }
    }

    // MARK: - list state

    private var listView: some View {
        VStack(spacing: 0) {
            ScrollView {
                LazyVStack(spacing: Theme.spacing.sm) {
                    HStack(spacing: Theme.spacing.ms) {
                        // M05 miniature: the dial lives on as the 64pt leading mark.
                        InstrumentDial(mode: .listening(scanning: scanning, dimmed: false), size: 44, scanStartNonce: scanNonce) { EmptyView() } gap: { EmptyView() }
                        SectionLabel("Nearby · \(devices.count)") {
                            Text(selected != nil ? "Tap another to switch" : "Tap one to choose")
                                .font(.system(size: Theme.typography.caption))
                                .foregroundStyle(Theme.colors.textSecondary)
                        }
                    }
                    if let error {
                        NoticeView(tone: .problem, text: error)
                    } else if let notice {
                        NoticeView(tone: .info, text: notice)
                    }
                    ForEach(Array(devices.enumerated()), id: \.element.id) { index, device in
                        DeviceCard(
                            device: device,
                            selected: device.id == selectedId,
                            disabled: actionBusy,
                            action: { onSelect(device.id) }
                        )
                        // M06 card arrival: +8Y, 32ms stagger, capped.
                        .transition(.opacity.combined(with: .offset(y: 8)))
                        .animation(
                            (reduceMotion ? Motion.reduced() : Motion.entrance(0.28)).delay(Double(min(index, 3)) * 0.032),
                            value: devices.map(\.id)
                        )
                    }
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.top, Theme.spacing.sm)
                .padding(.bottom, Theme.spacing.lg)
            }
            DockView {
                if let selected {
                    AppButton(
                        label: openBusy ? "Unlocking \(dogeshName(selected))" : "Unlock \(dogeshName(selected))",
                        icon: "lock.open",
                        loading: openBusy,
                        disabled: actionBusy,
                        action: { onUnlock(selected) }
                    )
                    AppButton(
                        label: scanLabel,
                        icon: "arrow.clockwise",
                        variant: .ghost,
                        size: .md,
                        loading: scanning,
                        disabled: actionBusy,
                        action: onScan
                    )
                } else {
                    AppButton(label: scanLabel, icon: "magnifyingglass", loading: scanning, disabled: actionBusy, action: onScan)
                }
            }
        }
    }

    // MARK: - empty states

    private var emptyView: some View {
        VStack(spacing: 0) {
            GeometryReader { geometry in
                let radarSize = min(geometry.size.width - Theme.spacing.xxl * 2, geometry.size.height * 0.34, 280)
                ScrollView {
                    VStack(spacing: Theme.spacing.lg) {
                        InstrumentDial(
                            mode: .listening(scanning: scanning, dimmed: !bluetoothReady),
                            size: radarSize,
                            scanStartNonce: scanNonce
                        ) {
                            BrandMark(size: radarSize * 0.26)
                        } gap: {
                            EmptyView()
                        }
                        .frame(maxWidth: .infinity)

                        VStack(spacing: Theme.spacing.sm) {
                            Text(emptyTitle)
                                .font(.system(size: Theme.typography.title, weight: .bold))
                                .tracking(-0.5)
                                .foregroundStyle(Theme.colors.textPrimary)
                                .multilineTextAlignment(.center)
                                .accessibilityAddTraits(.isHeader)
                            Text(emptyBody)
                                .font(.system(size: Theme.typography.body))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: 320)
                        .id(emptyTitle)
                        .transition(.opacity)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, Theme.spacing.lg)
                    .padding(.vertical, Theme.spacing.lg)
                }
            }
            if bluetoothStatus != .unsupported {
                DockView {
                    if let error {
                        NoticeView(tone: .problem, text: error)
                    } else if let notice {
                        NoticeView(tone: .info, text: notice)
                    }
                    if bluetoothReady {
                        AppButton(label: scanLabel, icon: "magnifyingglass", loading: scanning, disabled: actionBusy, action: onScan)
                    } else {
                        AppButton(
                            label: bluetoothStatus == .denied ? "Open Settings" : bluetoothStatus == .off ? "Turn on Bluetooth" : "Allow Bluetooth",
                            icon: bluetoothStatus == .denied ? "gearshape" : "antenna.radiowaves.left.and.right",
                            loading: bluetoothStatus == .checking,
                            action: onAllow
                        )
                    }
                }
            }
        }
    }

    private func dogeshName(_ device: BleDevice) -> String {
        let name = device.name?.trimmingCharacters(in: .whitespaces) ?? ""
        return name.isEmpty ? "Dogasur" : name
    }
}

private struct DeviceCard: View {
    let device: BleDevice
    let selected: Bool
    let disabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: {
            Haptics.select()
            action()
        }) {
            HStack(spacing: Theme.spacing.md) {
                ZStack {
                    Circle()
                        .fill(selected ? Theme.colors.accentSoft : Theme.colors.surfaceHigh)
                        .frame(width: 44, height: 44)
                    SignalBars(level: signalLevel(device.rssi), color: selected ? Theme.colors.accent : Theme.colors.textPrimary)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(device.name?.trimmingCharacters(in: .whitespaces).isEmpty == false ? device.name! : "Dogasur")
                        .font(.system(size: Theme.typography.body, weight: .semibold))
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                    Text(signalLabel(device.rssi))
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
                ZStack {
                    Circle()
                        .stroke(selected ? Theme.colors.accent : Theme.colors.textTertiary, lineWidth: 2)
                        .frame(width: 24, height: 24)
                    if selected {
                        Circle()
                            .fill(Theme.colors.accent)
                            .frame(width: 24, height: 24)
                        Image(systemName: "checkmark")
                            .font(.system(size: 12, weight: .bold))
                            .foregroundStyle(Theme.colors.onAccent)
                    }
                }
            }
            .padding(.horizontal, Theme.spacing.md)
            .padding(.vertical, Theme.spacing.ms)
            .frame(minHeight: 76)
            .background(selected ? Theme.colors.surfaceRaised : Theme.colors.surface)
            .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous)
                    .stroke(selected ? Theme.colors.accent : Theme.colors.hairline, lineWidth: 1)
            )
            .opacity(disabled && !selected ? 0.5 : 1)
            // M07 selection latch.
            .animation(Motion.inPlace(Motion.fast), value: selected)
        }
        .buttonStyle(CardPressStyle())
        .disabled(disabled)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityLabel("\(device.name ?? "Dogasur"), \(signalLabel(device.rssi))")
    }
}

/// Card press scale (.985).
struct CardPressStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.985 : 1)
            .opacity(configuration.isPressed ? 0.86 : 1)
            .animation(.easeOut(duration: 0.08), value: configuration.isPressed)
    }
}

private struct PreviousRideBanner: View {
    let ride: RideRecord
    let ending: Bool
    let onEnd: () -> Void

    var body: some View {
        HStack(spacing: Theme.spacing.ms) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: Theme.spacing.sm) {
                    LiveDot(color: Theme.colors.warning)
                    Text("Previous ride still open")
                        .font(.system(size: Theme.typography.label, weight: .bold))
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                }
                Text("\(ride.deviceName) · Started \(formatClock(ride.startedAt))")
                    .font(.system(size: Theme.typography.caption))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .lineLimit(1)
            }
            Spacer()
            AppButton(
                label: "End ride",
                variant: .dangerTonal,
                size: .sm,
                loading: ending,
                disabled: ending,
                accessibilityHint: "End previous ride on \(ride.deviceName) from server",
                action: onEnd
            )
        }
        .padding(.leading, Theme.spacing.md)
        .padding(.trailing, Theme.spacing.sm)
        .padding(.vertical, Theme.spacing.sm)
        .background(Theme.colors.warningSoft)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.warning, lineWidth: 0.5))
        .padding(.horizontal, Theme.spacing.lg)
        .padding(.bottom, Theme.spacing.sm)
        .transition(.opacity.combined(with: .offset(y: -8)))
    }
}
