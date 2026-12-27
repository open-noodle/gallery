import CoreGraphics
import UIMotion

/// Where everything of an open memory stands, and what a finger does to it. Springs are stepped, so whatever moves keeps its place
/// and speed when it is turned around. Places are shares of the screen; across, forwards is the way the language reads.
struct MemoryStage {
  enum Axis { case none, photos, memories }

  enum Outcome: Equatable {
    case none, next, previous, leave
    case memory(Int)
  }

  /// What is open, which decides what a drag can do.
  struct Open: Equatable {
    var memory: Int
    var count: Int
    var photo: Int
    var photos: Int
    var hasEnded: Bool { memory >= count }
  }

  /// 0 in its card, 1 the whole screen.
  var grow = SpringMotion(Motion.flight)
  /// The photo that is seen, as it slides.
  var shot = SpringMotion(Motion.shot)
  /// What the finger adds across photos, and across memories.
  var pullX = SpringMotion(Motion.turn)
  var pullY = SpringMotion(Motion.turn)
  /// Sideways, while a pull closes.
  var sideways = SpringMotion(Motion.turn)
  private(set) var axis = Axis.none
  private(set) var isClosing = false
  var size = CGSize(width: 1, height: 1)
  var isRightToLeft = false

  private var isDown = false
  private var base = 0.0
  /// The memory that is on its way out, and which side of the open one it is on.
  private var outgoing: (memory: Int, slot: Int)?

  // MARK: Places

  /// How far a pull past either end has gone towards closing, 0 to 1.
  func closing(_ open: Open) -> Double {
    guard axis == .memories else { return 0 }
    let y = pullY.value
    if y > 0, open.memory == 0 { return min(y / MemoryShape.closeOver, 1) }
    if y < 0, open.hasEnded { return min(-y / MemoryShape.closeOver, 1) }
    return 0
  }

  /// The memories that can be seen, the closing page among them, and how far from the middle each is, in heights.
  func places(_ open: Open) -> [(memory: Int, offset: Double)] {
    guard axis == .memories else { return [(open.memory, 0)] }
    let pull = closing(open) == 0 ? pullY.value : 0
    return (-1...1).compactMap { slot in
      let memory = outgoing?.slot == slot ? outgoing?.memory ?? 0 : open.memory + slot
      return (0...open.count).contains(memory) ? (memory, Double(slot) + pull) : nil
    }
  }

  /// From one slide to the next, in points.
  static func step(_ width: Double) -> Double { width + MemoryShape.slideGap }

  /// Of a slide of the open memory, in steps.
  func offset(photo: Int) -> Double { Double(photo) - shot.value + pullX.value }

  /// What is shifted while a pull closes, in points.
  func closingShift(_ open: Open) -> CGSize {
    closing(open) > 0 ? CGSize(width: sideways.value * size.width, height: pullY.value * size.height) : .zero
  }

  /// Between its card and the screen. A bit further either way, as the spring goes.
  func frame(from card: CGRect) -> CGRect {
    let q = max(MemoryShape.overshoot, grow.value)
    let width = max(1, card.width + (size.width - card.width) * q), height = max(1, card.height + (size.height - card.height) * q)
    let x = card.midX + (size.width / 2 - card.midX) * q, y = card.midY + (size.height / 2 - card.midY) * q
    return CGRect(x: x - width / 2, y: y - height / 2, width: width, height: height)
  }

  var corner: Double {
    let q = min(max(grow.value, 0), 1)
    return grow.isResting && q == 1 ? 0 : MemoryShape.cardCorner + (MemoryShape.screenCorner - MemoryShape.cardCorner) * q
  }

  /// The part of a screen the photos of a collage share: all of it but the foot.
  static func collage(_ screen: CGSize) -> CGSize { CGSize(width: screen.width, height: max(1, screen.height - MemoryShape.collageFoot)) }

  /// The same part of a frame on its way there. A card has no foot.
  static func collage(in frame: CGSize, screen: CGSize) -> CGSize {
    CGSize(width: frame.width, height: max(1, frame.height - (screen.height - collage(screen).height) * grown(frame, screen: screen)))
  }

  /// 0 as high as a card, 1 as high as the screen.
  private static func grown(_ frame: CGSize, screen: CGSize) -> Double {
    min(max((frame.height - MemoryShape.cardHeight) / max(1, screen.height - MemoryShape.cardHeight), 0), 1)
  }

  /// A photo of `ratio` in a frame: fills a card, shows whole on the whole screen, and anything between on the way. One that is
  /// nearly the screen's shape fills that too.
  static func picture(_ ratio: Double, in frame: CGSize, screen: CGSize) -> CGSize {
    let shape = frame.width / max(1, frame.height), cover = cover(ratio, in: frame)
    let full = screen.width / max(1, screen.height)
    if full * (1 - MemoryShape.fills) < ratio, full * (1 + MemoryShape.fills) > ratio { return cover }
    let fit = ratio > shape ? CGSize(width: frame.width, height: frame.width / ratio) : CGSize(width: frame.height * ratio, height: frame.height)
    let t = grown(frame, screen: screen)
    return CGSize(width: max(1, cover.width + (fit.width - cover.width) * t), height: max(1, cover.height + (fit.height - cover.height) * t))
  }

  /// A photo of `ratio` that fills a frame.
  static func cover(_ ratio: Double, in frame: CGSize) -> CGSize {
    ratio > frame.width / max(1, frame.height)
      ? CGSize(width: frame.height * ratio, height: frame.height) : CGSize(width: frame.width, height: frame.width / ratio)
  }

  // MARK: Time

  var isResting: Bool { grow.isResting && shot.isResting && pullX.isResting && pullY.isResting && sideways.isResting }

  /// True while anything moves.
  mutating func step(_ seconds: Double, reduced: Bool) -> Bool {
    let moved = [
      grow.step(seconds, reduced: reduced), shot.step(seconds, reduced: reduced), pullX.step(seconds, reduced: reduced),
      pullY.step(seconds, reduced: reduced), sideways.step(seconds, reduced: reduced),
    ]
    if !isDown, axis == .memories, pullY.isResting, pullY.value == 0, !isClosing {
      axis = .none
      outgoing = nil
    }
    return moved.contains(true)
  }

  mutating func open() { grow.target = 1 }

  /// A slide follows the finger that asked for it. One that comes by itself is there at once, and whoever draws it fades it in.
  mutating func show(photo: Int, byItself: Bool = false) {
    if byItself { shot.snap(to: Double(photo)) } else { shot.target = Double(photo) }
  }

  /// To another memory, from where the finger left it.
  mutating func turn(from memory: Int, to next: Int) {
    axis = .memories
    let way = next > memory ? 1 : -1
    // From the closing page to the first memory, what lies between is not passed.
    outgoing = (memory, -way)
    pullY.hold(at: pullY.value + Double(way))
    pullY.target = 0
    pullX.snap(to: 0)
    shot.snap(to: 0)
  }

  mutating func leave() {
    isClosing = true
    grow.target = 0
    for spring in [\MemoryStage.pullX, \.pullY, \.sideways] {
      self[keyPath: spring].token = Motion.flight
      self[keyPath: spring].target = 0
    }
  }

  // MARK: Fingers

  mutating func down() {
    guard !isClosing else { return }
    isDown = true
    // Another memory that is on its way is caught where it is. Photos are not: taps come faster than they slide.
    if axis == .memories { base = pullY.value }
  }

  mutating func drag(_ translation: CGSize, _ open: Open) {
    guard isDown, !isClosing else { return }
    if axis == .none, (translation.width * translation.width + translation.height * translation.height).squareRoot() > MemoryShape.slop {
      axis = abs(translation.width) > abs(translation.height) ? .photos : .memories
      base = axis == .photos ? pullX.value : pullY.value
    }
    switch axis {
    case .none: break
    case .photos:
      let x = forwards(translation.width)
      let isPast = open.hasEnded || open.photo == 0 && x > 0
      pullX.hold(at: base + x / Self.step(size.width) * (isPast ? MemoryShape.end : 1))
    case .memories:
      pullY.hold(at: base + translation.height / size.height)
      sideways.hold(at: closing(open) > 0 ? translation.width / size.width * MemoryShape.closeSideways : 0)
    }
  }

  /// `location` across, in points. `isTap`: short, and of one finger.
  mutating func up(_ translation: CGSize, speed: CGSize, at location: Double, isTap: Bool, _ open: Open) -> Outcome {
    guard isDown, !isClosing else { return .none }
    isDown = false
    switch axis {
    case .none:
      guard isTap, !open.hasEnded else { return .none }
      let x = isRightToLeft ? size.width - location : location
      return x < size.width * MemoryShape.back ? .previous : .next
    case .photos:
      axis = .none
      pullX.target = 0
      if open.hasEnded { return .none }
      let x = forwards(translation.width), v = forwards(speed.width), far = size.width * MemoryShape.photoAt
      if x < -far || v < -MemoryShape.speed { return open.photo + 1 < open.photos ? .next : .none }
      if x > far || v > MemoryShape.speed { return .previous }
      return .none
    case .memories:
      let y = translation.height, v = speed.height, isFast = abs(v) > MemoryShape.speed, far = size.height * MemoryShape.memoryAt
      if closing(open) > 0, abs(y) > size.height * MemoryShape.closeAt || isFast && v * y > 0 { return .leave }
      pullY.target = 0
      sideways.target = 0
      if y < 0, !open.hasEnded, -y > far || v < -MemoryShape.speed { return .memory(open.memory + 1) }
      if y > 0, open.memory > 0, y > far || v > MemoryShape.speed { return .memory(open.memory - 1) }
      return .none
    }
  }

  /// The system took the finger away: everything goes back.
  mutating func cancel() {
    guard isDown, !isClosing else { return }
    isDown = false
    pullX.target = 0
    pullY.target = 0
    sideways.target = 0
    if axis == .photos { axis = .none }
  }

  /// Positive is back, towards where reading begins.
  private func forwards(_ x: Double) -> Double { isRightToLeft ? -x : x }
}
