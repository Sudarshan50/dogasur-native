import SwiftUI

/// Ride log: who is riding right now, and who rode what, when, and for how long.
struct RidesScreen: View {
    @ObservedObject var store: RideLogStore
    let title: String
    let endRideLabel: String
    let onBack: () -> Void
    let onEndRide: (RideRecord) -> Void

    @State private var query = ""
    @State private var confirmEndRide: RideRecord?

    private static let searchAfter = 5
    private static let historyLimit = 200

    private var needle: String { query.trimmingCharacters(in: .whitespaces).lowercased() }

    private func matches(_ ride: RideRecord) -> Bool {
        needle.isEmpty ||
            ride.riderName.lowercased().contains(needle) ||
            ride.riderId.lowercased().contains(needle) ||
            ride.deviceName.lowercased().contains(needle)
    }

    var body: some View {
        VStack(spacing: 0) {
            ScreenHeader(
                title: title,
                subtitle: store.log == nil ? "Who rode, when, and for how long" : nil,
                large: true,
                leading: { IconButton(icon: "chevron.left", label: "Back", action: onBack) },
                trailing: {}
            )

            TimelineView(.periodic(from: Date(), by: 1)) { context in
                let now = Int64(context.date.timeIntervalSince1970 * 1000) + store.clockOffsetMs
                let active = (store.log?.active ?? []).filter(matches)
                let history = store.log?.history ?? []
                let days = groupRidesByDay(history.filter(matches), now: now)
                let sum = store.log.map { rideTotals($0, now: now) }
                let total = (store.log?.active.count ?? 0) + history.count

                ScrollView {
                    VStack(spacing: Theme.spacing.lg) {
                        if let error = store.error {
                            NoticeView(tone: .problem, text: error, title: "Couldn't load rides")
                        }

                        if store.log == nil && store.error == nil {
                            VStack(spacing: Theme.spacing.sm) {
                                ProgressView().tint(Theme.colors.accent)
                                Text("Loading rides")
                                    .font(.system(size: Theme.typography.label))
                                    .foregroundStyle(Theme.colors.textSecondary)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, Theme.spacing.xxl)
                        }

                        if let log = store.log, total == 0 {
                            VStack(spacing: Theme.spacing.sm) {
                                ZStack {
                                    Circle()
                                        .fill(Theme.colors.surfaceRaised)
                                        .frame(width: 64, height: 64)
                                    Image(systemName: "clock.arrow.circlepath")
                                        .font(.system(size: 28))
                                        .foregroundStyle(Theme.colors.textSecondary)
                                }
                                .padding(.bottom, Theme.spacing.sm)
                                Text("No rides yet")
                                    .font(.system(size: Theme.typography.heading, weight: .bold))
                                    .tracking(-0.4)
                                    .foregroundStyle(Theme.colors.textPrimary)
                                    .accessibilityAddTraits(.isHeader)
                                Text("Rides show up here as soon as someone unlocks a Dogasur.")
                                    .font(.system(size: Theme.typography.body))
                                    .foregroundStyle(Theme.colors.textSecondary)
                                    .multilineTextAlignment(.center)
                                    .frame(maxWidth: 300)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, Theme.spacing.xxl)
                        }

                        if let sum, total > 0 {
                            HStack(spacing: Theme.spacing.sm) {
                                RideTile(value: "\(sum.riding)", label: "Riding now", live: sum.riding > 0)
                                RideTile(value: "\(sum.ridesToday)", label: "Rides today", live: false)
                                RideTile(value: sum.timeTodayMs > 0 ? formatDuration(sum.timeTodayMs) : "0m", label: "Time today", live: false)
                            }
                        }

                        if total > RidesScreen.searchAfter {
                            SearchField(value: $query, placeholder: "Search rider or Dogasur", accessibilityLabel: "Search rides")
                        }

                        if store.log != nil, total > 0 {
                            rideSection(
                                title: "Riding now",
                                inset: Theme.spacing.md + 44 + Theme.spacing.ms,
                                meta: active.isEmpty ? nil : "\(active.count)",
                                empty: active.isEmpty ? (needle.isEmpty ? "No one is riding right now." : "No one riding matches that.") : nil,
                                content: {
                                    ForEach(active) { ride in
                                        ActiveRideRow(ride: ride, now: now, endRideLabel: endRideLabel, onEndRide: { confirmEndRide = ride })
                                    }
                                }
                            )
                        }

                        ForEach(days) { day in
                            rideSection(
                                title: day.label,
                                inset: Theme.spacing.md + 40 + Theme.spacing.ms,
                                meta: "\(day.rides.count) \(day.rides.count == 1 ? "ride" : "rides") · \(formatDuration(day.totalMs))",
                                empty: nil,
                                content: {
                                    ForEach(day.rides) { ride in
                                        HistoryRideRow(ride: ride, now: now)
                                    }
                                }
                            )
                        }

                        if !history.isEmpty && days.isEmpty {
                            Text("No finished rides match that.")
                                .font(.system(size: Theme.typography.label))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .padding(.horizontal, Theme.spacing.xs)
                        }

                        if history.count >= RidesScreen.historyLimit {
                            Text("Showing the latest \(RidesScreen.historyLimit) rides.")
                                .font(.system(size: Theme.typography.label))
                                .foregroundStyle(Theme.colors.textSecondary)
                                .frame(maxWidth: 300)
                        }
                    }
                    .padding(.horizontal, Theme.spacing.lg)
                    .padding(.bottom, Theme.spacing.lg)
                    .frame(maxWidth: .infinity)
                }
                .scrollIndicators(.hidden)
                .refreshable { store.refresh() }
            }

            if store.error != nil && store.log == nil {
                DockView {
                    AppButton(label: "Try again", icon: "arrow.clockwise", variant: .tonal, loading: store.loading, action: store.refresh)
                }
            }
        }
        .alert("End this ride?", isPresented: Binding(get: { confirmEndRide != nil }, set: { if !$0 { confirmEndRide = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button(endRideLabel, role: .destructive) {
                if let confirmEndRide {
                    onEndRide(confirmEndRide)
                }
            }
        } message: {
            if let ride = confirmEndRide {
                Text("\(ride.riderName) on \(ride.deviceName) is still going. This stops it and closes the ride.")
            }
        }
    }

    private func rideSection<Content: View>(title: String, inset: CGFloat, meta: String?, empty: String?, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: Theme.spacing.sm) {
            SectionLabel(title) {
                if let meta {
                    Text(meta)
                        .font(.system(size: Theme.typography.caption, weight: .bold))
                        .foregroundStyle(Theme.colors.textSecondary)
                }
            }
            if let empty {
                Text(empty)
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .padding(.horizontal, Theme.spacing.xs)
            } else {
                VStack(spacing: 0) {
                    content()
                }
                .background(Theme.colors.surface)
                .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
            }
        }
    }
}

private struct RideTile: View {
    let value: String
    let label: String
    let live: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.spacing.sm) {
            Text(value)
                .font(.telemetry(Theme.typography.title, weight: .bold))
                .tracking(-0.5)
                .foregroundStyle(live ? Theme.colors.accent : Theme.colors.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            HStack(spacing: Theme.spacing.sm) {
                if live {
                    LiveDot(size: 6)
                }
                Text(label)
                    .font(.system(size: Theme.typography.label, weight: .medium))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(minHeight: 72)
        .padding(Theme.spacing.md)
        .background(live ? Theme.colors.accentSoft : Theme.colors.surface)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(live ? Color.clear : Theme.colors.hairline, lineWidth: 0.5))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label), \(value)")
    }
}

private struct ActiveRideRow: View {
    let ride: RideRecord
    let now: Int64
    let endRideLabel: String
    let onEndRide: () -> Void

    var body: some View {
        VStack(spacing: Theme.spacing.ms) {
            HStack(spacing: Theme.spacing.ms) {
                ZStack(alignment: .bottomTrailing) {
                    AvatarView(name: ride.riderName, size: 44)
                    ZStack {
                        Circle()
                            .fill(Theme.colors.surface)
                            .frame(width: 16, height: 16)
                        LiveDot(size: 8)
                    }
                    .offset(x: 2, y: 2)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(ride.riderName)
                        .font(.system(size: Theme.typography.body, weight: .semibold))
                        .foregroundStyle(Theme.colors.textPrimary)
                        .lineLimit(1)
                    Text(ride.deviceName)
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    Text(formatElapsed(rideMs(ride, now: now)))
                        .font(.telemetry(Theme.typography.body, weight: .bold))
                        .foregroundStyle(Theme.colors.textPrimary)
                    Text("since \(formatClock(ride.startedAt))")
                        .font(.system(size: Theme.typography.label))
                        .foregroundStyle(Theme.colors.textSecondary)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(ride.riderName) riding \(ride.deviceName), started \(formatClock(ride.startedAt)), \(formatElapsed(rideMs(ride, now: now)))")
            AppButton(
                label: endRideLabel,
                variant: .dangerTonal,
                size: .sm,
                accessibilityHint: "\(endRideLabel) \(ride.riderName)'s ride",
                action: onEndRide
            )
            .frame(maxWidth: 200, alignment: .trailing)
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(Theme.spacing.md)
    }
}

private struct HistoryRideRow: View {
    let ride: RideRecord
    let now: Int64

    var body: some View {
        HStack(spacing: Theme.spacing.ms) {
            AvatarView(name: ride.riderName, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(ride.riderName)
                    .font(.system(size: Theme.typography.body, weight: .semibold))
                    .foregroundStyle(Theme.colors.textPrimary)
                    .lineLimit(1)
                Text("\(formatClock(ride.startedAt)) – \(ride.endedAt.map { formatClock($0) } ?? "") · \(ride.deviceName)")
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(Theme.colors.textSecondary)
                    .lineLimit(1)
            }
            Spacer()
            Text(formatDuration(rideMs(ride, now: now)))
                .font(.telemetry(Theme.typography.body, weight: .semibold))
                .foregroundStyle(Theme.colors.textPrimary)
        }
        .padding(Theme.spacing.md)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(ride.riderName) rode \(ride.deviceName), \(formatDuration(rideMs(ride, now: now)))")
    }
}
