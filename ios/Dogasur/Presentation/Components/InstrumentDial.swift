import SwiftUI

/// The signature instrument: ONE rim, two jobs.
///
/// Listening mode: concentric rings + a 1.5-unit acid sweep (one revolution / 2400ms
/// linear, 24° trailing decay sector, one pulse per revolution) + the M04 scan-start ring
/// expansion. Ride mode: the same rim opened 80° at six o'clock (from 220° clockwise 280°
/// to 140°, compass angles), track #2A2E26, active length = 280° × charge, five 1×5 index
/// strokes. M09 handoff expands the closed listening rim into the open ride rim over
/// 360ms; M16 contracts it back on stop commit.
enum DialMode: Equatable {
    case listening(scanning: Bool, dimmed: Bool)
    case ride(charge: Double?, tint: Color, fresh: Bool, contracting: Bool)
}

struct InstrumentDial<Center: View, Gap: View>: View {
    let mode: DialMode
    let size: CGFloat
    /// M09: play the rim-handoff expansion the first time the ride dial appears.
    var handoff = false
    /// Bumped on every new scan start so M04 replays.
    var scanStartNonce = 0
    @ViewBuilder var center: () -> Center
    @ViewBuilder var gap: () -> Gap

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var sweepTurns: Double = 0
    @State private var pulse = false
    @State private var startRing = false
    /// 0 = closed listening ring, 1 = fully open ride rim (280°, gap at six).
    @State private var openness: Double = 0
    @State private var displayedCharge: Double = 0
    @State private var chargeArrived = false
    @State private var glowVisible = false

    // Ride rim geometry (SwiftUI degrees: 0° = 3 o'clock, positive clockwise).
    private let arcRotation: Double = 130 // compass 220°
    private let arcSweep: Double = 280

    var body: some View {
        ZStack {
            switch mode {
            case let .listening(scanning, dimmed):
                listeningDial(scanning: scanning, dimmed: dimmed)
            case let .ride(charge, tint, fresh, contracting):
                rideDial(charge: charge, tint: tint, fresh: fresh, contracting: contracting)
            }
        }
        .frame(width: size, height: size)
    }

    // MARK: - listening

    @ViewBuilder
    private func listeningDial(scanning: Bool, dimmed: Bool) -> some View {
        let c = size / 2
        Canvas { context, canvasSize in
            let center = CGPoint(x: canvasSize.width / 2, y: canvasSize.height / 2)
            for (index, scale) in [0.98, 0.68, 0.38].enumerated() {
                let radius = c * scale - 1
                let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                let path = Path(ellipseIn: rect)
                if index == 2 {
                    context.fill(path, with: .color(Theme.colors.surface))
                }
                context.stroke(path, with: .color(index == 0 ? Theme.colors.border : Theme.colors.hairline), lineWidth: 1)
            }
            var cross = Path()
            cross.move(to: CGPoint(x: center.x, y: canvasSize.height * 0.02))
            cross.addLine(to: CGPoint(x: center.x, y: canvasSize.height * 0.98))
            cross.move(to: CGPoint(x: canvasSize.width * 0.02, y: center.y))
            cross.addLine(to: CGPoint(x: canvasSize.width * 0.98, y: center.y))
            context.stroke(cross, with: .color(Theme.colors.hairline), lineWidth: 1)
        }
        .opacity(dimmed ? 0.45 : 1)

        if scanning && !reduceMotion {
            // 24° trailing decay sector + 1.5-unit leading edge, one revolution / 2400ms.
            ZStack {
                Canvas { context, canvasSize in
                    let center = CGPoint(x: canvasSize.width / 2, y: canvasSize.height / 2)
                    var sector = Path()
                    sector.move(to: center)
                    sector.addArc(center: center, radius: c, startAngle: .degrees(-24), endAngle: .degrees(0), clockwise: false)
                    sector.closeSubpath()
                    context.fill(sector, with: .conicGradient(
                        Gradient(stops: [
                            .init(color: Theme.colors.accent.opacity(0.32), location: 0),
                            .init(color: Theme.colors.accent.opacity(0), location: 24 / 360),
                        ]),
                        center: center,
                        angle: .degrees(0)
                    ))
                    var edge = Path()
                    edge.move(to: center)
                    edge.addLine(to: CGPoint(x: center.x, y: 1))
                    context.stroke(edge, with: .color(Theme.colors.accent.opacity(0.7)), lineWidth: 1.5)
                }
            }
            .rotationEffect(.degrees(sweepTurns * 360))
            .onAppear {
                sweepTurns = 0
                withAnimation(.linear(duration: 2.4).repeatForever(autoreverses: false)) {
                    sweepTurns = 1
                }
            }
            .onDisappear { sweepTurns = 0 }

            // One pulse per revolution.
            Circle()
                .stroke(Theme.colors.accent, lineWidth: 1.5)
                .scaleEffect(pulse ? 1 : 0.3)
                .opacity(pulse ? 0 : 0.5)
                .onAppear {
                    withAnimation(.easeOut(duration: 2.4).repeatForever(autoreverses: false)) {
                        pulse = true
                    }
                }
                .onDisappear { pulse = false }

            // M04 scan-start ring expansion (r32 → 118, 600ms, opacity .28 → 0).
            Circle()
                .stroke(Theme.colors.accent, lineWidth: 1.5)
                .frame(width: startRing ? 236 : 64, height: startRing ? 236 : 64)
                .opacity(startRing ? 0 : 0.28)
                .onAppear { replayStartRing() }
                .onChange(of: scanStartNonce) { _ in replayStartRing() }
        }
        center()
    }

    private func replayStartRing() {
        startRing = false
        withAnimation(.easeOut(duration: 0.6)) {
            startRing = true
        }
    }

    // MARK: - ride

    private var arcTrimEnd: Double {
        let open = arcSweep / 360
        return 1 + (open - 1) * openness
    }

    private func tickPath(in canvasSize: CGSize) -> Path {
        let center = CGPoint(x: canvasSize.width / 2, y: canvasSize.height / 2)
        let radius = size * 0.435
        var path = Path()
        for index in 0 ... 4 {
            let angle = (arcRotation + arcSweep * Double(index) / 4) * .pi / 180
            let cosA = CGFloat(cos(angle))
            let sinA = CGFloat(sin(angle))
            let inner = CGPoint(x: center.x + (radius - 2.5) * cosA, y: center.y + (radius - 2.5) * sinA)
            let outer = CGPoint(x: center.x + (radius + 2.5) * cosA, y: center.y + (radius + 2.5) * sinA)
            path.move(to: inner)
            path.addLine(to: outer)
        }
        return path
    }

    private var indexTicks: some View {
        Canvas { context, canvasSize in
            let path = tickPath(in: canvasSize)
            context.stroke(path, with: .color(Theme.colors.textTertiary), style: StrokeStyle(lineWidth: 1, lineCap: .round))
        }
        .opacity(openness)
    }

    @ViewBuilder
    private func chargeArc(stroke: CGFloat, tint: Color) -> some View {
        if glowVisible {
            let glowStart = max(0, displayedCharge - 8 / arcSweep) * (arcSweep / 360) * openness
            let glowEnd = displayedCharge * (arcSweep / 360) * openness
            Circle()
                .trim(from: glowStart, to: glowEnd)
                .rotation(.degrees(arcRotation))
                .stroke(tint.opacity(0.16), style: StrokeStyle(lineWidth: stroke * 2, lineCap: .round))
                .blur(radius: 4)
        }
        Circle()
            .trim(from: 0, to: displayedCharge * (arcSweep / 360) * openness)
            .rotation(.degrees(arcRotation))
            .stroke(tint, style: StrokeStyle(lineWidth: stroke, lineCap: .round))
    }

    @ViewBuilder
    private func rideDial(charge: Double?, tint: Color, fresh: Bool, contracting: Bool) -> some View {
        let stroke = max(1, size * 0.032)

        Circle()
            .trim(from: 0, to: arcTrimEnd)
            .rotation(.degrees(arcRotation))
            .stroke(Theme.colors.surfaceHigh, style: StrokeStyle(lineWidth: stroke, lineCap: .round))

        indexTicks

        if charge != nil && fresh {
            chargeArc(stroke: stroke, tint: tint)
        }

        center()
        VStack {
            Spacer()
            gap()
        }
        .opacity(openness)
        .onAppear {
            if handoff && !reduceMotion {
                withAnimation(Motion.entrance(Motion.large)) {
                    openness = 1
                }
            } else {
                openness = 1
            }
            updateCharge(charge, animated: true)
        }
        .onChange(of: contracting) { isContracting in
            // M16: stop commit contracts the rim back to the idle dial.
            withAnimation(reduceMotion ? Motion.reduced() : Motion.inPlace(Motion.large)) {
                openness = isContracting ? 0 : 1
            }
        }
        .onChange(of: charge) { value in
            updateCharge(value, animated: !reduceMotion)
        }
    }

    /// M10: the first charge reading sweeps the arc over 360ms with the trailing glow;
    /// later readings tween in place.
    private func updateCharge(_ charge: Double?, animated: Bool) {
        let target = min(1, max(0, (charge ?? 0) / 100))
        let firstArrival = charge != nil && !chargeArrived
        if firstArrival {
            chargeArrived = true
            glowVisible = true
            withAnimation(animated ? Motion.entrance(Motion.large) : .none) {
                displayedCharge = target
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + Motion.large) {
                withAnimation(.easeOut(duration: Motion.fast)) {
                    glowVisible = false
                }
            }
        } else {
            withAnimation(animated ? Motion.inPlace() : .none) {
                displayedCharge = target
            }
            if charge == nil {
                chargeArrived = false
                glowVisible = false
            }
        }
    }
}
