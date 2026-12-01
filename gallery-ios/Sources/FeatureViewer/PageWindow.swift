import Foundation

/// A part of a long list laid out in a scroll view, left to right or right to left. Only a part, because far from their origin
/// layers stand on rounded places; and one that a new list can move under a finger without moving what is on screen.
struct PageWindow: Equatable {
  /// Positions in the list. Empty for an empty list.
  private(set) var range: Range<Int>
  /// The position of the slot at the left; one the list does not have while it is moved.
  private var first: Int
  let rtl: Bool
  /// Positions on each side of the one it was made around.
  let radius: Int

  init(count: Int, around at: Int, radius: Int = 500, rtl: Bool) {
    self.radius = radius
    self.rtl = rtl
    guard count > 0 else {
      range = 0..<0
      first = 0
      return
    }
    let at = min(max(at, 0), count - 1)
    range = max(0, at - radius)..<min(count, at + radius + 1)
    first = rtl ? range.upperBound - 1 : range.lowerBound
  }

  func slot(of position: Int) -> Int { rtl ? first - position : position - first }
  private func position(of slot: Int) -> Int { rtl ? first - slot : first + slot }

  /// Nearest to `x`, for slots `pitch` wide.
  func position(atX x: Double, pitch: Double) -> Int {
    guard !range.isEmpty, pitch > 0, x.isFinite else { return 0 }
    return min(max(position(of: Int((x / pitch).rounded())), range.lowerBound), range.upperBound - 1)
  }

  func x(of position: Int, pitch: Double) -> Double { Double(slot(of: position)) * pitch }

  /// From the first slot, also where there is none any more, to the last one.
  func width(pitch: Double, gap: Double = 0) -> Double {
    guard !range.isEmpty else { return 0 }
    return Double(slot(of: rtl ? range.lowerBound : range.upperBound - 1) + 1) * pitch - gap
  }

  /// A window of the new list in which `to` stands where `from` stood.
  func moved(from: Int, to: Int, count: Int) -> PageWindow {
    guard count > 0 else { return PageWindow(count: 0, around: 0, radius: radius, rtl: rtl) }
    let to = min(max(to, 0), count - 1)
    var new = PageWindow(count: count, around: to, radius: radius, rtl: rtl)
    let slot = slot(of: from)
    new.first = rtl ? to + slot : to - slot
    // Nothing stands left of the first slot.
    new.range =
      rtl
      ? new.range.lowerBound..<min(new.range.upperBound, new.first + 1)
      : max(new.range.lowerBound, new.first)..<new.range.upperBound
    return new
  }
}
