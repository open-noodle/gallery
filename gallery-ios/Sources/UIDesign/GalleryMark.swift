import SwiftUI

// The Gallery mark (branding/assets/logo-mark.svg) as five shapes, so that each petal can move on its own. Converted from the
// SVG's paths by a script, command for command, on the SVG's own 35 × 35 grid (an `H` or `V` became a line).

/// One petal of the Gallery mark, placed in the rectangle it is given as in the whole mark: the petals of one mark share one
/// rectangle. In the SVG's order: blue (bottom), green (left), yellow (top), red (upper right), purple (right).
public struct GalleryMarkPetal: Shape {
  /// The SVG's view box: the petals' coordinates are on a square of this side.
  public static let grid: CGFloat = 35
  public static let count = 5
  /// The logo's colours, in the petals' order: #4E82F3, #6FC154, #ECB32A, #D72D26, #B17DFF.
  public static let colors: [Color] = [
    Color(red: 0x4E / 255, green: 0x82 / 255, blue: 0xF3 / 255), Color(red: 0x6F / 255, green: 0xC1 / 255, blue: 0x54 / 255),
    Color(red: 0xEC / 255, green: 0xB3 / 255, blue: 0x2A / 255), Color(red: 0xD7 / 255, green: 0x2D / 255, blue: 0x26 / 255),
    Color(red: 0xB1 / 255, green: 0x7D / 255, blue: 0xFF / 255),
  ]

  public let index: Int
  public init(_ index: Int) { self.index = index }

  public func path(in rect: CGRect) -> Path {
    let side = min(rect.width, rect.height)
    let unit = side / Self.grid
    let place = CGAffineTransform(translationX: rect.midX - side / 2, y: rect.midY - side / 2).scaledBy(x: unit, y: unit)
    return Self.outline(index).applying(place)
  }

  /// The petal on the 35 × 35 grid; nothing for an index past the fifth.
  public static func outline(_ index: Int) -> Path {
    func P(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }
    var p = Path()
    switch index {
    case 0:
      p.move(to: P(16.5215, 18.7948))
      p.addCurve(to: P(16.8813, 18.6032), control1: P(16.6436, 18.7351), control2: P(16.7638, 18.6712))
      p.addCurve(to: P(18.0005, 18.9033), control1: P(17.4263, 18.286), control2: P(18.155, 17.9719))
      p.addCurve(to: P(20.405, 27.8911), control1: P(17.422, 22.7332), control2: P(19.1382, 24.407))
      p.addCurve(to: P(19.9155, 32.5651), control1: P(21.0625, 29.6412), control2: P(20.7605, 31.2829))
      p.addCurve(to: P(10.1585, 31.5052), control1: P(17.4756, 36.2676), control2: P(11.7853, 35.6156))
      p.addCurve(to: P(16.5215, 18.7948), control1: P(8.09407, 26.2891), control2: P(11.3001, 21.3384))
      p.closeSubpath()
    case 1:
      p.move(to: P(16.3378, 15.9009))
      p.addCurve(to: P(16.6347, 16.1772), control1: P(16.4333, 15.9965), control2: P(16.5323, 16.0887))
      p.addCurve(to: P(16.6898, 17.3146), control1: P(17.1108, 16.5877), control2: P(17.64, 17.171))
      p.addCurve(to: P(8.72299, 22.3364), control1: P(12.7998, 17.9583), control2: P(11.7079, 20.0774))
      p.addCurve(to: P(4.04226, 23.3237), control1: P(7.23053, 23.4908), control2: P(5.54589, 23.7161))
      p.addCurve(to: P(2.05412, 13.8891), control1: P(-0.299532, 22.1901), control2: P(-1.4261, 16.6777))
      p.addCurve(to: P(16.3374, 15.9009), control1: P(6.47102, 10.3503), control2: P(12.2591, 11.8128))
      p.addLine(to: P(16.3378, 15.9009))
      p.closeSubpath()
    case 2:
      p.move(to: P(19.0855, 14.8349))
      p.addCurve(to: P(18.9095, 15.1974), control1: P(19.0223, 14.9536), control2: P(18.9634, 15.0746))
      p.addCurve(to: P(17.8241, 15.6004), control1: P(18.6587, 15.7686), control2: P(18.257, 16.4429))
      p.addCurve(to: P(10.4959, 9.71599), control1: P(15.9981, 12.1681), control2: P(13.6075, 11.8041))
      p.addCurve(to: P(8.09292, 5.65208), control1: P(8.91598, 8.67951), control2: P(8.17688, 7.17695))
      p.addCurve(to: P(16.6209, 0.880936), control1: P(7.8495, 1.24911), control2: P(12.8434, -1.50615))
      p.addCurve(to: P(19.0855, 14.8345), control1: P(21.4149, 3.90987), control2: P(21.7865, 9.76475))
      p.addLine(to: P(19.0855, 14.8349))
      p.closeSubpath()
    case 3:
      p.move(to: P(20.9676, 17.0704))
      p.addCurve(to: P(20.5616, 17.0182), control1: P(20.8332, 17.0481), control2: P(20.6976, 17.0307))
      p.addCurve(to: P(19.8356, 16.1296), control1: P(19.9308, 16.9604), control2: P(19.1532, 16.7941))
      p.addCurve(to: P(23.2731, 7.47103), control1: P(22.5972, 13.3648), control2: P(22.2116, 11.0205))
      p.addCurve(to: P(26.4683, 3.97223), control1: P(23.7892, 5.67589), control2: P(25.0171, 4.52185))
      p.addCurve(to: P(33.7272, 10.458), control1: P(30.6599, 2.38462), control2: P(34.8727, 6.19451))
      p.addCurve(to: P(20.9676, 17.0704), control1: P(32.2733, 15.8687), control2: P(26.7152, 18.0249))
      p.closeSubpath()
    case 4:
      p.move(to: P(19.3827, 19.518))
      p.addCurve(to: P(19.308, 19.123), control1: P(19.3627, 19.3857), control2: P(19.338, 19.2537))
      p.addCurve(to: P(19.9446, 18.1708), control1: P(19.1689, 18.5163), control2: P(19.09, 17.7391))
      p.addCurve(to: P(29.3974, 18.7037), control1: P(23.4772, 19.8941), control2: P(25.6298, 18.8096))
      p.addCurve(to: P(33.7754, 20.6051), control1: P(31.2965, 18.6308), control2: P(32.794, 19.4201))
      p.addCurve(to: P(29.7332, 29.3846), control1: P(36.6093, 24.0268), control2: P(34.2191, 29.1366))
      p.addCurve(to: P(19.3827, 19.518), control1: P(24.0407, 29.6995), control2: P(20.2339, 25.1778))
      p.closeSubpath()
    default:
      break
    }
    return p
  }
}

/// The whole mark, petal on petal, in its colours. Decoration: hidden from VoiceOver.
public struct GalleryMark: View {
  public init() {}

  public var body: some View {
    ZStack {
      ForEach(0..<GalleryMarkPetal.count, id: \.self) { GalleryMarkPetal($0).fill(GalleryMarkPetal.colors[$0]) }
    }
    .aspectRatio(1, contentMode: .fit)
    .accessibilityHidden(true)
  }
}

/// The mark drawn into its centre like into a black hole, petal after petal, turning as it goes: at 1 it is whole, at 0
/// gone. Animating `shown` plays it either way, and turning round halfway goes back from where it stands.
public struct SwirlingMark: View, Animatable {
  public var shown: Double
  private let turns: Bool

  /// `turns` false (less motion): the petals only fade.
  public init(shown: Double, turns: Bool = true) {
    self.shown = shown
    self.turns = turns
  }

  nonisolated public var animatableData: Double {
    get { shown }
    set { shown = newValue }
  }

  public var body: some View {
    let p = min(1, max(0, shown))
    ZStack {
      ForEach(0..<GalleryMarkPetal.count, id: \.self) { i in
        // Each petal goes a little after the one before it, and all are gone at 0.
        let lag = Double(i) * 0.08, q = min(1, max(0, (p - lag * (1 - p)) / (1 - lag * (1 - p))))
        let eased = q * q * (3 - 2 * q)
        GalleryMarkPetal(i).fill(GalleryMarkPetal.colors[i])
          .scaleEffect(turns ? 0.05 + 0.95 * eased : 1)
          .rotationEffect(.degrees(turns ? (1 - eased) * (140 + Double(i) * 25) : 0))
          .opacity(turns ? min(1, eased * 2.2) : eased)
      }
    }
    .rotationEffect(.degrees(turns ? (1 - p) * 120 : 0))
    .aspectRatio(1, contentMode: .fit)
    .accessibilityHidden(true)
  }
}
