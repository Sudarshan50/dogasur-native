import SwiftUI

struct Segment: Identifiable {
    let key: String
    let label: String

    var id: String { key }
}

/// Sliding-thumb segmented control (touch spring).
struct SegmentedControl: View {
    let segments: [Segment]
    @Binding var value: String
    var disabled = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let inset: CGFloat = 4

    var body: some View {
        GeometryReader { geometry in
            let segmentWidth = (geometry.size.width - inset * 2) / CGFloat(max(1, segments.count))
            let selectedIndex = max(0, segments.firstIndex(where: { $0.key == value }) ?? 0)
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: Theme.radii.sm - inset, style: .continuous)
                    .fill(Theme.colors.surfaceHigh)
                    .overlay(RoundedRectangle(cornerRadius: Theme.radii.sm - inset, style: .continuous).stroke(Theme.colors.border, lineWidth: 0.5))
                    .frame(width: segmentWidth)
                    .offset(x: inset + CGFloat(selectedIndex) * segmentWidth)
                    .animation(reduceMotion ? Motion.reduced() : Motion.touchSpring, value: selectedIndex)
                HStack(spacing: 0) {
                    ForEach(segments) { segment in
                        Button {
                            guard segment.key != value else { return }
                            Haptics.select()
                            value = segment.key
                        } label: {
                            Text(segment.label)
                                .font(.system(size: Theme.typography.label, weight: .semibold))
                                .foregroundStyle(segment.key == value ? Theme.colors.textPrimary : Theme.colors.textSecondary)
                                .lineLimit(1)
                                .frame(maxWidth: .infinity)
                                .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(segment.key == value ? .isSelected : [])
                    }
                }
                .padding(.horizontal, inset)
            }
        }
        .frame(minHeight: 52)
        .padding(inset)
        .background(Theme.colors.background)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.sm, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.radii.sm, style: .continuous).stroke(Theme.colors.hairline, lineWidth: 0.5))
        .opacity(disabled ? 0.5 : 1)
        .disabled(disabled)
    }
}
