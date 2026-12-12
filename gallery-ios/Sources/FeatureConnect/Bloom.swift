import SwiftUI
import UIDesign
import UIMotion

// The sign-in intro, "Bloom" (the owner's web prototype of 2026-12-03, as Android has it: specs/2026-12-03-android-sign-in-intro-
// design.md). The logo's petals fly in and lock into the mark, the mark turns to rest and rises above the name, the logo's
// colours stay behind as light and the name arrives letter by letter. The form rises into place at once, so that it answers a
// touch while all that plays; a touch elsewhere ends the intro. Times: `BloomMotion`.

/// The brand's night, whatever the theme: the page is the brand's, not one of the app's.
enum Night {
  static let lift = Color(red: 0x17 / 255, green: 0x13 / 255, blue: 0x1D / 255)
  static let ink = Color(red: 0x0B / 255, green: 0x0A / 255, blue: 0x0D / 255)
  static let edge = Color(red: 0x06 / 255, green: 0x05 / 255, blue: 0x08 / 255)
  static let ivory = Color(red: 0xF6 / 255, green: 0xF1 / 255, blue: 0xE7 / 255)
  /// The main button: ivory in either theme.
  static let button = Accent(light: 0xF6F1E7, dark: 0xF6F1E7)
}

/// The intro's clock. `ConnectScreen` holds one, so it plays once while the sign-in screen is up: not again on the way back
/// from the password, and again after a sign-out.
@MainActor @Observable final class Intro {
  private(set) var start: Date?
  /// The short version, after a session ended: the logo and its light are in place from the start.
  private(set) var short = false
  /// Nothing of the intro moves any more: only the drift, the turning and the sheen.
  private(set) var isOver = false

  /// Starts the clock the first time only. Reduced motion, or VoiceOver, have it over at once.
  func begin(expired: Bool, still: Bool, now: Date = .now) {
    guard start == nil else { return }
    short = expired
    let into = still ? BloomMotion.end : expired ? BloomMotion.shortAt : 0
    start = now.addingTimeInterval(-into)
    isOver = still
  }

  /// A touch before the form is there ends the intro at once.
  func finish(now: Date = .now) {
    guard !isOver else { return }
    start = now.addingTimeInterval(-BloomMotion.end)
    isOver = true
  }

  /// Marks the intro over once its time has passed.
  func waitForTheEnd() async {
    guard let start, !isOver else { return }
    let left = BloomMotion.end - Date.now.timeIntervalSince(start)
    if left > 0 { try? await Task.sleep(for: .seconds(left)) }
    if !Task.isCancelled { isOver = true }
  }

  /// Seconds into the intro, held at its end once it is over.
  func at(_ date: Date) -> Double { isOver ? BloomMotion.end : min(ambient(date), BloomMotion.end) }

  /// For the logo and its light, which the short version starts with in place.
  func logoAt(_ date: Date) -> Double { short ? BloomMotion.end : at(date) }

  /// For what goes on for ever.
  func ambient(_ date: Date) -> Double { start.map { max(date.timeIntervalSince($0), 0) } ?? 0 }
}

/// The night, the light of the five colours, and the ring that flares out of the logo. `start` is where the logo appears, in
/// this view's space.
struct BloomBackdrop: View {
  let intro: Intro
  let reduced: Bool

  var body: some View {
    TimelineView(.animation(minimumInterval: intro.isOver ? BloomMotion.ambientFrame : nil, paused: reduced)) { time in
      Canvas { ctx, size in draw(&ctx, size, time.date) }
    }
    .ignoresSafeArea()
    .accessibilityHidden(true)
  }

  private func draw(_ ctx: inout GraphicsContext, _ size: CGSize, _ date: Date) {
    // The CSS radial-gradient(120% 80% at 50% 30%): a circle squashed into the ellipse.
    let rx = size.width * 1.2, ry = size.height * 0.8
    ctx.drawLayer { night in
      night.translateBy(x: size.width / 2, y: size.height * 0.3)
      night.scaleBy(x: 1, y: ry / rx)
      let dark = Gradient(stops: [.init(color: Night.lift, location: 0), .init(color: Night.ink, location: 0.6), .init(color: Night.edge, location: 1)])
      night.fill(Path(CGRect(x: -rx * 3, y: -rx * 3, width: rx * 6, height: rx * 6)), with: .radialGradient(dark, center: .zero, startRadius: 0, endRadius: rx))
    }
    let t = intro.logoAt(date), ambient = intro.ambient(date)
    // The light: discs of 260 points and more, softened by 60 (the prototype's blur), as gradients rather than blurs.
    let gather = CGPoint(x: size.width / 2, y: size.height * 0.3)
    for (i, color) in GalleryMarkPetal.colors.enumerated() {
      let light = BloomMotion.light(i, at: t, ambient: ambient, reduced: reduced)
      guard light.progress > 0 else { continue }
      let r = CGFloat(130 + 15 * i + 60) * (0.2 + 0.8 * light.progress)
      let soft = Gradient(stops: [
        .init(color: color, location: 0), .init(color: color, location: 0.38), .init(color: color.opacity(0.7), location: 0.55),
        .init(color: color.opacity(0.32), location: 0.72), .init(color: color.opacity(0.08), location: 0.87), .init(color: color.opacity(0), location: 1),
      ])
      let center = CGPoint(x: gather.x + light.x, y: gather.y + light.y)
      var orb = ctx
      orb.blendMode = .screen
      orb.opacity = 0.28 * light.progress
      orb.fill(Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2)), with: .radialGradient(soft, center: center, startRadius: 0, endRadius: r))
    }
    // The ring: the five colours around, blurred, flaring out of the logo and gone.
    if !intro.short, let ring = BloomMotion.ring(at: t) {
      ctx.drawLayer { glow in
        glow.opacity = ring.opacity
        glow.addFilter(.blur(radius: 30))
        glow.translateBy(x: size.width / 2, y: size.height / 2)
        glow.rotate(by: .degrees(ring.degrees))
        glow.scaleBy(x: ring.scale, y: ring.scale)
        let colors = GalleryMarkPetal.colors + [GalleryMarkPetal.colors[0]]
        glow.fill(Path(ellipseIn: CGRect(x: -170, y: -170, width: 340, height: 340)), with: .conicGradient(Gradient(colors: colors), center: .zero, angle: .degrees(-90)))
      }
    }
  }
}

/// The logo, petal by petal: each flies in from its side spinning and locks into place, the whole turns to rest, rises by
/// `start` to where it is laid out (`side` points), and turns once a minute.
struct BloomMark: View {
  let intro: Intro
  let reduced: Bool
  /// From where it rests to where it first appears.
  let start: CGSize
  let side: CGFloat

  static let full: CGFloat = 132
  /// Where each petal comes from, in units of 70 and 90 of the logo's grid: bottom, left, top, upper right, right.
  private static let from: [(CGFloat, CGFloat)] = [(0, 1), (-1, 0.3), (-0.4, -1), (0.9, -0.6), (1, 0.5)]

  var body: some View {
    TimelineView(.animation(minimumInterval: intro.isOver ? BloomMotion.ambientFrame : nil, paused: reduced)) { time in
      let t = intro.logoAt(time.date)
      let rise = BloomMotion.rising(at: t), turn = BloomMotion.turn(at: t)
      let size = (Self.full + (side - Self.full) * rise) * (0.9 + 0.1 * turn)
      petals(t)
        .frame(width: Self.full, height: Self.full)
        .rotationEffect(.degrees(-200 * (1 - turn) + BloomMotion.spin(at: intro.ambient(time.date), reduced: reduced)))
        .scaleEffect(size / Self.full)
        .offset(x: start.width * (1 - rise), y: start.height * (1 - rise))
    }
    .frame(width: side, height: side)
    .accessibilityHidden(true)
  }

  private func petals(_ t: Double) -> some View {
    let unit = Self.full / GalleryMarkPetal.grid
    return ZStack {
      ForEach(0..<GalleryMarkPetal.count, id: \.self) { i in
        let p = BloomMotion.petal(i, at: t), left = 1 - p
        let (x, y) = Self.from[i]
        GalleryMarkPetal(i)
          .fill(GalleryMarkPetal.colors[i])
          .scaleEffect(0.4 + 0.6 * p)
          .rotationEffect(.degrees((i % 2 == 1 ? 300 : -300) * left))
          .offset(x: x * 70 * left * unit, y: y * 90 * left * unit)
          .opacity(min(1, p / 0.35))
      }
    }
  }
}

/// The name, letter by letter: each rises a little, sharpens out of a blur and appears.
struct BloomLetters: TextRenderer {
  /// Seconds into the intro.
  var at: Double
  var em: CGFloat

  var displayPadding: EdgeInsets { EdgeInsets(top: 16, leading: 16, bottom: 16, trailing: 16) }

  func draw(layout: Text.Layout, in ctx: inout GraphicsContext) {
    let slices = layout.flatMap { $0 }.flatMap { $0 }
    for (i, slice) in slices.enumerated() {
      let p = BloomMotion.letter(i, of: slices.count, at: at)
      guard p > 0 else { continue }
      var letter = ctx
      letter.opacity = p
      if p < 1 {
        letter.translateBy(x: 0, y: (1 - p) * 0.35 * em)
        letter.addFilter(.blur(radius: (1 - p) * 8))
      }
      letter.draw(slice)
    }
  }
}

/// The intro's light at rest, behind the sign-in's later pages.
struct NightBackdrop: View {
  @State private var intro = {
    let intro = Intro()
    intro.begin(expired: false, still: true)
    return intro
  }()

  var body: some View { BloomBackdrop(intro: intro, reduced: true) }
}

extension View {
  /// The sign-in's later pages (password, new password) in the welcome page's night, so that the two read as one app: its light
  /// at rest behind dark lists, and the ivory main button. The app's own look starts once somebody is signed in (U16).
  func nightPage() -> some View {
    scrollContentBackground(.hidden)
      .background { NightBackdrop().ignoresSafeArea() }
      .environment(\.colorScheme, .dark)
      .environment(\.accent, Night.button)
      .tint(Night.ivory)
      .nightBar()
  }

  /// The bar's title and buttons light on the night: the bar takes its scheme from the stack, not from the page.
  func nightBar() -> some View {
    #if os(iOS)
      toolbarColorScheme(.dark, for: .navigationBar)
    #else
      self
    #endif
  }

  /// The name below the logo is the page's title: no bar over the art.
  func barHidden() -> some View {
    #if os(iOS)
      toolbarVisibility(.hidden, for: .navigationBar)
    #else
      self
    #endif
  }

  /// The `index`th part of the form, rising 22 points into place and appearing.
  func arrive(_ index: Int, at t: Double) -> some View {
    let p = BloomMotion.form(index, at: t)
    return opacity(p).offset(y: 22 * (1 - p))
  }

  /// A light that sweeps across the main button every few seconds once the intro is over.
  func sheen(_ intro: Intro, reduced: Bool) -> some View {
    overlay {
      if intro.isOver, !reduced {
        TimelineView(.animation(minimumInterval: BloomMotion.ambientFrame)) { time in
          GeometryReader { box in
            if let x = BloomMotion.sheen(at: intro.ambient(time.date)) {
              LinearGradient(
                stops: [.init(color: .white.opacity(0), location: 0.35), .init(color: .white.opacity(0.4), location: 0.5), .init(color: .white.opacity(0), location: 0.65)],
                startPoint: UnitPoint(x: 0, y: 0.4), endPoint: UnitPoint(x: 1, y: 0.6)
              )
              .offset(x: x * box.size.width)
            }
          }
        }
        .clipShape(Capsule())
        .allowsHitTesting(false)
        .accessibilityHidden(true)
      }
    }
  }
}
