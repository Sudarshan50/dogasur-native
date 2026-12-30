import SwiftUI

/// A person's first initial in a true circle.
struct AvatarView: View {
    let name: String
    let size: CGFloat

    var body: some View {
        ZStack {
            Circle()
                .fill(Theme.colors.surfaceHigh)
                .overlay(Circle().stroke(Theme.colors.border, lineWidth: 0.5))
            Text(name.trimmingCharacters(in: .whitespaces).prefix(1).uppercased().isEmpty ? "?" : name.trimmingCharacters(in: .whitespaces).prefix(1).uppercased())
                .font(.system(size: size * 0.4, weight: .bold))
                .foregroundStyle(Theme.colors.textPrimary)
        }
        .frame(width: size, height: size)
    }
}
