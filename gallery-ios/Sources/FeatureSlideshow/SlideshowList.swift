import CoreAPI
import CoreModel
import Foundation
import UITimeline

/// The photos a slideshow goes through, fixed when it starts: a timeline, an album, a selection.
public struct SlideshowList: Sendable {
  public let count: Int
  private let keyAt: @Sendable (Int) -> RowKey

  public init(_ index: TimelineIndex) {
    count = index.size
    keyAt = { index.key($0) }
  }

  public init(_ keys: [RowKey]) {
    count = keys.count
    keyAt = { keys[$0] }
  }

  /// Nil outside the list.
  public func key(_ i: Int) -> RowKey? { i >= 0 && i < count ? keyAt(i) : nil }
}

/// Which slide follows (Flutter's `nextIndexAfter`): on in the direction, around at an end when it repeats, any other one when
/// shuffled. Nil ends the slideshow.
public enum SlideshowOrder {
  public static func next(
    after index: Int, count: Int, _ settings: SlideshowSettings, random: (Int) -> Int = { Int.random(in: 0..<$0) }
  ) -> Int? {
    guard count > 0 else { return nil }
    var next: Int
    switch settings.direction {
    case .forward: next = index + 1
    case .backward: next = index - 1
    case .shuffle:
      // Another one than this, where there is another: Flutter's may draw the same photo again.
      guard count > 1 else { return settings.repeats ? 0 : nil }
      let drawn = random(count - 1)
      return drawn >= index ? drawn + 1 : drawn
    }
    if next < 0 || next >= count {
      guard settings.repeats else { return nil }
      next = settings.direction == .forward ? 0 : count - 1
    }
    return next
  }
}
