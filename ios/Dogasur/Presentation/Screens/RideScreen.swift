import SwiftUI

/// The ride instrument: the listening rim opened into the battery gauge (M09), speed in
/// the center, charge in the 80° gap, elapsed beneath, metrics below, hold-to-stop (M15).
struct RideScreen: View {
    let ride: ActiveRide
    let stopping: Bool
    let unlocking: Bool
    let endingOnServer: Bool
    let error: String?
    let onStop: () -> Void
    let onUnlock: () -> Void
    let onEndOnServer: () -> Void
    let onOpenAccount: () -> Void

    @ObservedObject var telemetry: TelemetryStore

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var detailsOpen = false
    @State private var confirmEndOnServer = false
    @State private var lastSeverity: BatterySeverity = .healthy

    private enum BatterySeverity {
        case healthy, low, critical
    }

    // MARK: freshness derivation (M13)

    /// Readings are shown only while fresh; a broken link or 7.5s of silence dashes them.
    private var displaySpeed: Double? { telemetry.fresh ? telemetry.latest?.speedKmh : nil }
    private var displaySoc: Double? { telemetry.fresh ? telemetry.latest?.socPercent : nil }
    private var displayRange: Double? { telemetry.fresh ? telemetry.latest?.rangeKm : nil }
    private var latestTrip: Double? { telemetry.fresh ? telemetry.latest?.tripKm : nil }
    private var latestOdometer: Double? { telemetry.fresh ? telemetry.latest?.odometerKm : nil }
    private var wheelLocked: Bool { telemetry.fresh && telemetry.latest?.wheelLocked == true }
    private var faultActive: Bool { telemetry.fresh && telemetry.latest?.faultActive == true }
    private var ignitionOn: Bool? { telemetry.fresh ? telemetry.latest?.ignitionOn : nil }
    private var reconnecting: Bool { telemetry.reconnecting }

    private var severity: BatterySeverity {
        guard let soc = displaySoc else { return .healthy }
        if soc <= 15 { return .critical }
        if soc < 20 { return .low }
        return .healthy
    }

    private var arcTint: Color {
        switch severity {
        case .healthy: return Theme.colors.accent
        case .low: return Theme.colors.warning
        case .critical: return Theme.colors.danger
        }
    }

    private var chargeTextColor: Color {
        severity == .healthy ? Theme.colors.textPrimary : arcTint
    }

    // State hierarchy: Stopping > connection > fault/locked-wheel > low charge > ordinary.
    private enum RideStatusLine {
        case stopping, connection, fault, low, ordinary
    }

    private var statusLine: RideStatusLine {
        if stopping { return .stopping }
        if reconnecting { return .connection }
        if faultActive || wheelLocked { return .fault }
        if severity != .healthy { return .low }
        return .ordinary
    }

    var body: some View {
        VStack(spacing: 0) {
            ScreenHeader(
                title: ride.name,
                subtitle: "Ride in progress",
                leading: {
                    IconButton(icon: "line.3.horizontal", label: "Open menu", hint: "Opens your account, ride history and admin tools", action: onOpenAccount)
                },
                trailing: {
                    if telemetry.fresh, !stopping {
                        StatusPill(label: "Live", tone: .accent, live: true)
                    }
                }
            )

            GeometryReader { geometry in
                let safeHeight = geometry.size.height - geometry.safeAreaInsets.top - geometry.safeAreaInsets.bottom
                let dialD = min(geometry.size.width - Theme.spacing.xxl * 2, 320, safeHeight * 0.43)
                ScrollView {
                    VStack(spacing: Theme.spacing.md) {
                        dial(dialD)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, Theme.spacing.sm)

                        elapsedLine

                        statusView

                        metricStrip

                        if telemetry.latest == nil {
                            Text("Stay near the bike. If the connection drops, unlock again. Ride time keeps running.")
                                .font(.system(size: Theme.typography.body))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: 280)
                        }

                        if telemetry.latest != nil {
                            batteryDetailsButton
                        }

                        AppButton(
                            label: "Away from the bike? End on server",
                            variant: .ghost,
                            size: .sm,
                            loading: endingOnServer,
                            disabled: stopping || unlocking || endingOnServer,
                            action: { confirmEndOnServer = true }
                        )
                    }
                    .padding(.horizontal, Theme.spacing.lg)
                    .padding(.top, Theme.spacing.sm)
                    .padding(.bottom, Theme.spacing.lg)
                }
                .scrollIndicators(.hidden)
            }

            DockView {
                if let error {
                    NoticeView(tone: .problem, text: error)
                }
                AppButton(
                    label: unlocking ? "Unlocking…" : "Unlock again",
                    icon: "lock.open",
                    variant: .tonal,
                    loading: unlocking,
                    disabled: stopping || unlocking || endingOnServer,
                    action: onUnlock
                )
                HoldButton(
                    label: "Hold to stop ride",
                    busyLabel: "Stopping…",
                    icon: "stop.circle",
                    loading: stopping,
                    disabled: unlocking || endingOnServer,
                    onComplete: onStop
                )
            }
        }
        .background(Theme.colors.background)
        .overlay {
            if detailsOpen {
                BatteryDetailsSheet(
                    telemetry: telemetry.latest,
                    updatedText: telemetry.updatedAgoText(),
                    onClose: { detailsOpen = false }
                )
                .transition(.opacity)
            }
        }
        .animation(reduceMotion ? Motion.reduced() : Motion.entrance(), value: detailsOpen)
        .alert("End ride on server?", isPresented: $confirmEndOnServer) {
            Button("Cancel", role: .cancel) {}
            Button("End on server", role: .destructive, action: onEndOnServer)
        } message: {
            Text("Use this only if you walked away and \(ride.name) is already turned off. No Bluetooth lock command will be sent.")
        }
        .onChange(of: severity) { next in
            // M12: one haptic per severity per ride.
            guard next != lastSeverity else { return }
            if next == .low, lastSeverity == .healthy { Haptics.warning() }
            if next == .critical, lastSeverity != .critical { Haptics.error() }
            lastSeverity = next
        }
        .onAppear { lastSeverity = severity }
    }

    // MARK: - the instrument

    @ViewBuilder
    private func dial(_ D: CGFloat) -> some View {
        InstrumentDial(
            mode: .ride(
                charge: displaySoc,
                tint: arcTint,
                fresh: telemetry.fresh,
                contracting: stopping // M16: stop commit contracts the rim back to idle.
            ),
            size: D,
            handoff: true
        ) {
            // Speed numeral centered at (0.5D, .425D); km/h at .60D.
            ZStack {
                Text(displaySpeed.map { "\(Int($0.rounded()))" } ?? "—")
                    .font(.telemetry(88, weight: .semibold))
                    .tracking(-2)
                    .foregroundStyle(Theme.colors.textPrimary)
                    .lineLimit(1)
                    .position(x: 0.5 * D, y: 0.425 * D)
                if !stopping {
                    Text("km/h")
                        .font(.system(size: Theme.typography.label, weight: .medium))
                        .foregroundStyle(Theme.colors.textSecondary)
                        .position(x: 0.5 * D, y: 0.60 * D)
                }
            }
            .frame(width: D, height: D)
        } gap: {
            // The 80° gap holds the charge reading: value at .795D, caption at .89D.
            ZStack {
                Text(displaySoc.map { "\(Int($0.rounded()))%" } ?? "—")
                    .font(.telemetry(Theme.typography.heading, weight: .bold))
                    .foregroundStyle(chargeTextColor)
                    .position(x: 0.5 * D, y: 0.795 * D)
                Text("Battery")
                    .font(.system(size: Theme.typography.caption, weight: .semibold))
                    .tracking(0.8)
                    .foregroundStyle(Theme.colors.textSecondary)
                    .textCase(.uppercase)
                    .position(x: 0.5 * D, y: 0.89 * D)
            }
            .frame(width: D, height: D)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(gaugeLabel)
    }

    private var gaugeLabel: String {
        [
            displaySoc.map { "Battery \(Int($0.rounded())) percent" } ?? "Battery unknown",
            displaySpeed.map { "Speed \(Int($0.rounded())) kilometres per hour" },
        ].compactMap { $0 }.joined(separator: ", ")
    }

    private var elapsedLine: some View {
        TimelineView(.periodic(from: Date(), by: 1)) { context in
            Text(formatElapsed(max(0, Int64(context.date.timeIntervalSince1970 * 1000) - ride.startedAt)))
                .font(.telemetry(Theme.typography.heading, weight: .semibold))
                .foregroundStyle(Theme.colors.textPrimary)
        }
    }

    // MARK: - status area

    @ViewBuilder
    private var statusView: some View {
        switch statusLine {
        case .stopping:
            EmptyView()
        case .connection:
            // "Reconnecting…" shows only during an actual attempt.
            Text("Reconnecting…")
                .font(.system(size: Theme.typography.label))
                .foregroundStyle(Theme.colors.warning)
                .transition(.opacity)
        case .fault:
            if wheelLocked {
                NoticeView(tone: .warning, text: "Wheel locked. Unlock again to keep riding.")
                    .transition(.opacity)
            } else {
                Text("Fault reported — see battery details")
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(Theme.colors.danger)
                    .transition(.opacity)
            }
        case .low, .ordinary:
            let states = rideStates
            if !states.isEmpty {
                Text(states.joined(separator: " · "))
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .transition(.opacity)
            }
        }
    }

    private var rideStates: [String] {
        guard telemetry.fresh, telemetry.latest != nil else { return [] }
        var states: [String] = []
        if telemetry.latest?.wheelLocked == false { states.append("Unlocked") }
        if ignitionOn == true { states.append("Powered on") }
        if ignitionOn == false { states.append("Powered off") }
        return states
    }

    // MARK: - metrics + details

    private var metricStrip: some View {
        HStack(spacing: 0) {
            MetricCell(label: "Est. range", value: displayRange.map { "\(Int($0.rounded()))" }, unit: "km")
            metricDivider
            MetricCell(label: "This ride", value: latestTrip.map { String(format: "%.1f", $0) }, unit: "km")
            metricDivider
            MetricCell(label: "Odometer", value: latestOdometer.map { groupThousands(Int($0.rounded())) }, unit: "km")
        }
        .padding(.vertical, Theme.spacing.md)
        .background(Theme.colors.surface)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
    }

    private var metricDivider: some View {
        Rectangle()
            .fill(Theme.colors.border)
            .frame(width: 0.5)
            .padding(.vertical, Theme.spacing.xs)
    }

    private var batteryDetailsButton: some View {
        ListGroup(inset: listIconRowInset) {
            ListRow(
                title: "Battery details",
                subtitle: "Voltage, temperature and controller",
                icon: severity == .healthy ? "battery.100" : "battery.25",
                iconTone: severity == .healthy ? .neutral : .danger,
                chevron: true,
                action: { detailsOpen = true },
                trailing: {
                    if faultActive {
                        StatusPill(label: "Fault", tone: .danger)
                    }
                }
            )
        }
    }

    private func groupThousands(_ value: Int) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .decimal
        return formatter.string(from: NSNumber(value: value)) ?? String(value)
    }
}

private struct MetricCell: View {
    let label: String
    let value: String?
    let unit: String

    var body: some View {
        VStack(spacing: Theme.spacing.xs) {
            Text(label.uppercased())
                .font(.system(size: Theme.typography.caption, weight: .bold))
                .tracking(0.8)
                .foregroundStyle(Theme.colors.textSecondary)
                .lineLimit(1)
            HStack(alignment: .firstTextBaseline, spacing: Theme.spacing.xs) {
                Text(value ?? "—")
                    .font(.telemetry(Theme.typography.title, weight: .bold))
                    .tracking(-0.5)
                    .foregroundStyle(Theme.colors.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                if value != nil {
                    Text(unit)
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, Theme.spacing.md)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(value == nil ? "\(label) unknown" : "\(label) \(value!) \(unit)")
    }
}

/// Battery details sheet (M14 detents): Battery pack / Motor controller / Lock unit,
/// omitting rows the bike never reported.
private struct BatteryDetailsSheet: View {
    let telemetry: VehicleTelemetry?
    let updatedText: String
    let onClose: () -> Void

    var body: some View {
        BottomSheet(title: "Battery details", subtitle: updatedText, onClose: onClose) {
            if sections.isEmpty {
                Text("Details appear once the bike reports its status. Stay close to it.")
                    .font(.system(size: Theme.typography.body))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .padding(.vertical, Theme.spacing.lg)
            } else {
                ForEach(sections, id: \.title) { section in
                    ListGroup(title: section.title) {
                        ForEach(Array(section.rows.enumerated()), id: \.offset) { index, row in
                            if index > 0 {
                                ListSeparator()
                            }
                            ListRow(title: row.label, value: row.value, valueTone: row.tone)
                        }
                    }
                }
            }
        }
    }

    private struct DetailRow {
        let label: String
        let value: String
        var tone: ListValueTone = .default
    }

    private struct Section {
        let title: String
        let rows: [DetailRow]
    }

    private var sections: [Section] {
        guard let t = telemetry else { return [] }
        let nbsp = "\u{00A0}"
        var pack: [DetailRow] = []
        if let soc = t.socPercent {
            pack.append(DetailRow(label: "Charge", value: "\(formatPercent(soc))%", tone: soc < 20 ? .danger : .default))
        }
        if let v = t.packVoltage { pack.append(DetailRow(label: "Voltage", value: String(format: "%.1f%@V", v, nbsp))) }
        if let a = t.packCurrent { pack.append(DetailRow(label: "Current", value: String(format: "%.1f%@A", a, nbsp))) }
        if let c = t.packTempC { pack.append(DetailRow(label: "Temperature", value: "\(Int(c.rounded()))\(nbsp)°C")) }
        if let state = t.bmsState {
            let fault = state == "Fault" || state == "Critical Fault"
            pack.append(DetailRow(label: "State", value: state, tone: fault ? .danger : .default))
        }
        if let thermal = t.thermalRunaway {
            pack.append(DetailRow(label: "Thermal", value: thermal ? "Fault" : "Normal", tone: thermal ? .danger : .default))
        }

        var motor: [DetailRow] = []
        if let c = t.mcsTempC { motor.append(DetailRow(label: "Temperature", value: "\(Int(c.rounded()))\(nbsp)°C")) }
        if let state = t.mcuState {
            motor.append(DetailRow(label: "State", value: state, tone: state == "Fault" ? .danger : .default))
        }
        if let mode = t.operatingMode { motor.append(DetailRow(label: "Mode", value: mode)) }

        var unit: [DetailRow] = []
        if let locked = t.wheelLocked {
            unit.append(DetailRow(label: "Wheel", value: locked ? "Locked" : "Unlocked", tone: locked ? .warning : .default))
        }
        if let on = t.ignitionOn {
            unit.append(DetailRow(label: "Power", value: on ? "On" : "Off"))
        }
        if let v = t.internalBatteryV {
            let charging = t.internalCharging == true ? " · Charging" : ""
            unit.append(DetailRow(label: "Backup battery", value: String(format: "%.2f%@V%@", v, nbsp, charging)))
        }
        if let v = t.externalBatteryV {
            unit.append(DetailRow(label: "Vehicle supply", value: String(format: "%.1f%@V", v, nbsp)))
        }
        if let gsm = t.gsmSignal {
            unit.append(DetailRow(label: "Cellular signal", value: "\(gsm)"))
        }

        return [
            Section(title: "Battery pack", rows: pack),
            Section(title: "Motor controller", rows: motor),
            Section(title: "Lock unit", rows: unit),
        ].filter { !$0.rows.isEmpty }
    }

    private func formatPercent(_ value: Double) -> String {
        value == value.rounded() ? "\(Int(value))" : String(format: "%.1f", value)
    }
}
