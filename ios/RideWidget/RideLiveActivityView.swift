import ActivityKit
import SwiftUI
import WidgetKit

private enum RideTheme {
    static let surface = Color(red: 0x16 / 255, green: 0x18 / 255, blue: 0x14 / 255)
    static let accent = Color(red: 0xC5 / 255, green: 0xF2 / 255, blue: 0x5A / 255)
    static let primary = Color(red: 0xED / 255, green: 0xF0 / 255, blue: 0xE7 / 255)
    static let secondary = Color(red: 0xA9 / 255, green: 0xAE / 255, blue: 0x9F / 255)
    static let warning = Color(red: 0xFF / 255, green: 0xB5 / 255, blue: 0x47 / 255)
}

private extension RideAttributes.ContentState {
    var isLowBattery: Bool { state == "low-battery" }
    var isReconnecting: Bool { state == "reconnecting" }
    var isStopping: Bool { state == "stopping" }

    var stateLabel: String {
        switch state {
        case "low-battery": return "Low battery"
        case "reconnecting": return "Reconnecting"
        case "stopping": return "Ending ride"
        default: return "Riding"
        }
    }

    var stateColor: Color {
        (isLowBattery || isReconnecting) ? RideTheme.warning : RideTheme.secondary
    }

    var batteryColor: Color {
        isLowBattery ? RideTheme.warning : RideTheme.accent
    }

    var startedDate: Date { Date(timeIntervalSince1970: startedAt) }

    /// Unknown readings render as dashes (never 0). The system marks the whole activity
    /// stale past the publisher's staleDate — there is no custom staleness payload.
    var speedText: String {
        guard !isStopping, let speed = speedKmh else { return "—" }
        return "\(Int(speed.rounded()))"
    }

    var batteryText: String {
        guard let soc = socPercent else { return "—" }
        return "\(Int(soc.rounded()))%"
    }

    var rangeText: String {
        guard let range = rangeKm else { return "—" }
        return "\(Int(range.rounded())) km"
    }
}

/// Lock Screen: 42pt speed left in white, 32pt charge right in acid, dash for unknown.
struct RideLockScreenView: View {
    let state: RideAttributes.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "bicycle")
                    .font(.system(size: 16, weight: .medium))
                Text(state.bikeName)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(RideTheme.primary)
                    .lineLimit(1)
                    .truncationMode(.tail)
                Spacer()
                Text(state.stateLabel)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(state.stateColor)
            }

            HStack(alignment: .lastTextBaseline) {
                HStack(alignment: .lastTextBaseline, spacing: 4) {
                    Text(state.speedText)
                        .font(.system(size: 42, weight: .bold).monospacedDigit())
                        .foregroundStyle(RideTheme.primary)
                    if !state.isStopping {
                        Text("km/h")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(RideTheme.secondary)
                    }
                }
                Spacer()
                if !state.isReconnecting {
                    HStack(alignment: .center, spacing: 5) {
                        Image(systemName: state.isLowBattery ? "battery.0" : "battery.100")
                            .font(.system(size: 22, weight: .regular))
                            .foregroundStyle(state.batteryColor)
                        Text(state.batteryText)
                            .font(.system(size: 32, weight: .bold).monospacedDigit())
                            .foregroundStyle(state.batteryColor)
                    }
                }
            }

            HStack {
                Text("Elapsed")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(RideTheme.secondary)
                Text(state.startedDate, style: .timer)
                    .font(.system(size: 15, weight: .semibold).monospacedDigit())
                    .foregroundStyle(RideTheme.primary)
                Spacer()
                Text("Est. range")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(RideTheme.secondary)
                Text(state.rangeText)
                    .font(.system(size: 15, weight: .semibold).monospacedDigit())
                    .foregroundStyle(RideTheme.primary)
            }
        }
        .padding(14)
        .background(RideTheme.surface)
        .activityBackgroundTint(RideTheme.surface)
    }
}

struct RideLiveActivityConfiguration: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RideAttributes.self) { context in
            RideLockScreenView(state: context.state)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HStack(spacing: 4) {
                        Image(systemName: "bicycle")
                            .font(.system(size: 14))
                        Text(context.state.bikeName)
                            .font(.system(size: 13, weight: .semibold))
                            .lineLimit(1)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(context.state.stateLabel)
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(context.state.stateColor)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(alignment: .lastTextBaseline) {
                        HStack(alignment: .lastTextBaseline, spacing: 3) {
                            Text(context.state.speedText)
                                .font(.system(size: 34, weight: .bold).monospacedDigit())
                            if !context.state.isStopping {
                                Text("km/h")
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundStyle(RideTheme.secondary)
                            }
                        }
                        Spacer()
                        if !context.state.isReconnecting {
                            HStack(alignment: .center, spacing: 4) {
                                Image(systemName: context.state.isLowBattery ? "battery.0" : "battery.100")
                                    .font(.system(size: 18))
                                    .foregroundStyle(context.state.batteryColor)
                                Text(context.state.batteryText)
                                    .font(.system(size: 27, weight: .bold).monospacedDigit())
                                    .foregroundStyle(context.state.batteryColor)
                            }
                        }
                    }
                    HStack {
                        Text("Elapsed")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(RideTheme.secondary)
                        Text(context.state.startedDate, style: .timer)
                            .font(.system(size: 13, weight: .semibold).monospacedDigit())
                        Spacer()
                        Text("Est. range")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(RideTheme.secondary)
                        Text(context.state.rangeText)
                            .font(.system(size: 13, weight: .semibold).monospacedDigit())
                    }
                    .padding(.horizontal, 7)
                }
            } compactLeading: {
                if context.state.isReconnecting {
                    Image(systemName: "antenna.radiowaves.left.and.right.slash")
                        .foregroundStyle(RideTheme.warning)
                } else {
                    VStack(spacing: 0) {
                        Text(context.state.speedText)
                            .font(.system(size: 17, weight: .bold).monospacedDigit())
                        Text("km/h")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(RideTheme.secondary)
                    }
                }
            } compactTrailing: {
                if context.state.isStopping {
                    Text("Ending")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(RideTheme.primary)
                } else {
                    Text(context.state.batteryText)
                        .font(.system(size: 14, weight: .semibold).monospacedDigit())
                        .foregroundStyle(context.state.batteryColor)
                }
            } minimal: {
                if context.state.isReconnecting {
                    Image(systemName: "antenna.radiowaves.left.and.right.slash")
                        .foregroundStyle(RideTheme.warning)
                } else if context.state.isStopping {
                    Image(systemName: "stop.fill")
                        .foregroundStyle(RideTheme.secondary)
                } else if context.state.isLowBattery {
                    Image(systemName: "battery.0")
                        .foregroundStyle(RideTheme.warning)
                } else {
                    Image(systemName: "bicycle")
                        .foregroundStyle(RideTheme.accent)
                }
            }
        }
    }
}
