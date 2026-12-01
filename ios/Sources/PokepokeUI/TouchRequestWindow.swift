import SwiftUI
import PokepokeKit

/// "TA 想让你亲亲 TA 的左脸颊": the character's touch request, or its retry line after a miss. A glass card over a dim
/// scrim that swallows touches until the button is tapped. Same layout as Android: a 286 pt design card scaled as a whole.
struct TouchRequestWindow: View {
    let message: String
    let button: String
    let onConfirm: () -> Void

    var body: some View {
        GeometryReader { geo in
            let scale = min(geo.size.width / 385, geo.size.height / 290, 1.16)
            ZStack {
                Color(red: 0.11, green: 0.07, blue: 0.13).opacity(0.25).ignoresSafeArea()
                    .contentShape(Rectangle()).onTapGesture {}
                VStack(spacing: 8 * scale) {
                    Text("“\(message)”")
                        .font(.system(size: 15 * scale)).italic()
                        .foregroundStyle(Glass.ink)
                        .multilineTextAlignment(.center)
                        .lineSpacing(8 * scale)
                        .frame(maxWidth: .infinity, minHeight: 54 * scale)
                        .padding(.horizontal, 6 * scale).padding(.vertical, 9 * scale)
                    Button(action: onConfirm) {
                        ZStack {
                            RequestRule().frame(height: 5 * scale)
                            Text(button).font(.system(size: 13 * scale, design: .serif)).tracking(1.2 * scale)
                                .foregroundStyle(Color(red: 1, green: 0.87, blue: 0.84))
                        }
                        .frame(width: 126 * scale)
                        .frame(minHeight: max(44, 48 * scale))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressScale())
                }
                .padding(.horizontal, 25 * scale).padding(.top, 30 * scale).padding(.bottom, 12 * scale)
                .frame(width: 286 * scale)
                .glassFrame(radius: 4)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .accessibilityAddTraits(.isModal)
    }
}

/// A thin rule fading out to both sides, with a small diamond at each end of the label.
private struct RequestRule: View {
    var body: some View {
        Canvas { context, size in
            let ink = Color(red: 0.95, green: 0.78, blue: 0.80).opacity(0.72)
            let midY = size.height / 2
            for mirror in [false, true] {
                func x(_ f: CGFloat) -> CGFloat { size.width * (mirror ? 1 - f : f) }
                var line = Path()
                line.move(to: CGPoint(x: x(0), y: midY)); line.addLine(to: CGPoint(x: x(0.23), y: midY))
                let colors = mirror ? [ink, .clear] : [.clear, ink]
                context.stroke(line, with: .linearGradient(Gradient(colors: colors),
                                                           startPoint: CGPoint(x: min(x(0), x(0.23)), y: midY),
                                                           endPoint: CGPoint(x: max(x(0), x(0.23)), y: midY)), lineWidth: 0.6)
                var diamond = Path()
                diamond.move(to: CGPoint(x: x(0.25), y: midY - size.height * 0.32))
                diamond.addLine(to: CGPoint(x: x(0.265), y: midY))
                diamond.addLine(to: CGPoint(x: x(0.25), y: midY + size.height * 0.32))
                diamond.addLine(to: CGPoint(x: x(0.235), y: midY))
                diamond.closeSubpath()
                context.fill(diamond, with: .color(ink))
            }
        }
    }
}
