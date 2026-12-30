import SwiftUI

/// Four ascending bars; `level` 0–4 lights that many. Decorative.
struct SignalBars: View {
    let level: Int
    var color: Color = Theme.colors.textPrimary

    var body: some View {
        HStack(alignment: .bottom, spacing: 3) {
            ForEach(0 ..< 4, id: \.self) { index in
                RoundedRectangle(cornerRadius: 2)
                    .fill(index < level ? color : Theme.colors.border)
                    .frame(width: 4, height: 6 + CGFloat(index) * 4)
            }
        }
        .frame(height: 18)
        .accessibilityHidden(true)
    }
}
