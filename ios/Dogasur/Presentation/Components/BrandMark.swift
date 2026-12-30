import SwiftUI

/// The Dogasur mark in a fixed circle, with an optional breathing halo.
struct BrandMark: View {
    let size: CGFloat
    var glow = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var breath = false

    var body: some View {
        let ring: CGFloat = size >= 72 ? 3 : 2
        ZStack {
            if glow && !reduceMotion {
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [Theme.colors.accent.opacity(0.22), Theme.colors.accent.opacity(0)],
                            center: .center,
                            startRadius: size * 0.36,
                            endRadius: size * 1.2
                        )
                    )
                    .frame(width: size * 2.4, height: size * 2.4)
                    .opacity(breath ? 1 : 0.7)
                    .scaleEffect(breath ? 1.02 : 0.94)
                    .animation(.easeInOut(duration: 3.2).repeatForever(autoreverses: true), value: breath)
            }
            Circle()
                .fill(Theme.colors.surfaceHigh)
                .frame(width: size, height: size)
            Image("dogasur-mark")
                .resizable()
                .scaledToFill()
                .frame(width: size - ring * 2, height: size - ring * 2)
                .clipShape(Circle())
        }
        .frame(width: size, height: size)
        .accessibilityLabel("Dogasur")
        .onAppear { breath = true }
    }
}
