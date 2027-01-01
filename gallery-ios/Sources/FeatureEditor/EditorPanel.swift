#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Something to know that takes one line: a tap shows the whole of it, and a swipe to either side puts it away.
struct ShortNote: View {
  let short: String
  let whole: String
  let dismiss: () -> Void
  @State private var isOpen = false
  @State private var aside: CGFloat = 0
  @State private var width: CGFloat = 300
  @Environment(\.motionPolicy) private var policy
  @Environment(\.strings) private var tr

  var body: some View {
    Button { withAnimation(policy.move(Motion.photo)) { isOpen.toggle() } } label: {
      HStack(alignment: .firstTextBaseline, spacing: 8) {
        Image(systemName: "info.circle").foregroundStyle(.secondary)
        Text(isOpen ? whole : short).lineLimit(isOpen ? nil : 1).fixedSize(horizontal: false, vertical: true)
          .frame(maxWidth: .infinity, alignment: .leading)
        Image(systemName: "chevron.down").imageScale(.small).foregroundStyle(.secondary).rotationEffect(.degrees(isOpen ? 180 : 0))
      }
      .font(.subheadline)
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    .offset(x: aside)
    .opacity(1 - min(abs(aside) / width, 1))
    .simultaneousGesture(
      DragGesture(minimumDistance: 12)
        .onChanged { if aside != 0 || abs($0.translation.width) > abs($0.translation.height) { aside = $0.translation.width } }
        .onEnded { end in
          let isAway = aside != 0 && max(abs(aside), abs(end.predictedEndTranslation.width)) > width * 0.4
          withAnimation(policy.move(Motion.photo)) { if isAway { dismiss() } else { aside = 0 } }
        })
    .accessibilityElement(children: .ignore)
    .accessibilityAddTraits(.isButton)
    .accessibilityLabel(whole)
    .accessibilityAction(named: tr(S.close)) { dismiss() }
    .accessibilityIdentifier("editor-device-note")
    .onAppear { AccessibilityNotification.Announcement(whole).post() }
  }
}

/// A finger that pulls the panel up, or down again from the top of what scrolls in it. What scrolls waits until it is neither.
struct PanelPull: UIGestureRecognizerRepresentable {
  /// Pulled up, the panel takes this share of the screen.
  static let share = 0.56
  /// Pulled up this far of the way, or this fast in points a second, it stays up.
  static let staysAt = 0.35, speed = 600.0

  let isOn: Bool
  let isUp: Bool
  let isAtTop: Bool
  /// How far down it went, and how fast it goes.
  let moved: (UIGestureRecognizer.State, CGFloat, CGFloat) -> Void

  final class Rules: NSObject, UIGestureRecognizerDelegate {
    var isUp = false, isAtTop = true

    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
      guard let pan = recognizer as? UIPanGestureRecognizer else { return false }
      let v = pan.velocity(in: nil)
      guard abs(v.y) > abs(v.x) * 1.1 else { return false }
      return isUp ? v.y > 0 && isAtTop : v.y < 0
    }

    func gestureRecognizer(_: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool { other.view is UIScrollView }
  }

  func makeCoordinator(converter: CoordinateSpaceConverter) -> Rules { Rules() }

  func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
    let made = UIPanGestureRecognizer()
    made.maximumNumberOfTouches = 1
    made.delegate = context.coordinator
    return made
  }

  func updateUIGestureRecognizer(_ recognizer: UIPanGestureRecognizer, context: Context) {
    recognizer.isEnabled = isOn
    (context.coordinator.isUp, context.coordinator.isAtTop) = (isUp, isAtTop)
  }

  func handleUIGestureRecognizerAction(_ recognizer: UIPanGestureRecognizer, context: Context) {
    // The panel moves with the finger, so not by its own space.
    moved(recognizer.state, recognizer.translation(in: nil).y, recognizer.velocity(in: nil).y)
  }
}
#endif
