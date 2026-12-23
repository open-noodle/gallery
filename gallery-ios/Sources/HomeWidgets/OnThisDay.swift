import CoreGraphics
import CoreModel
import Foundation

extension WidgetPlanner {
  /// Today's memories in the server's order (`specs/2026-12-15-native-widgets-design.md`, "2. On this day"): each entry a photo of
  /// one, with how long ago it was, its title and date. From medium up the memories are listed by their first photos, three
  /// beside it or four under it. Without memories, random photos of all, as a frame at its smallest draws them.
  public static func onThisDay(
    shelf contents: ShelfContents, size: HomeWidgetSize, pixels: CGSize, now: Date, state: WidgetState
  ) -> WidgetTimelinePlan {
    guard case let .ready(shelf) = contents, let set = shelf[.memories], !set.photos.isEmpty else {
      return frame(.all, caption: .off, size: .small, shelf: contents, pixels: pixels, now: now, state: state)
    }
    var seen = Set<String>()
    let firsts = set.photos.filter { photo in seen.insert(photo.memory?.id.description ?? photo.link.path).inserted }
    let rows: [ShelfPhoto] = switch size {
    case .small: []
    case .medium: Array(firsts.prefix(3))
    case .large, .extraLarge: Array(firsts.prefix(4))
    }
    let entries = set.photos.prefix(most).enumerated().map { at, photo in
      var entry = WidgetEntryPlan(date: now.addingTimeInterval(Double(at) * step), photo: photo, caption: photo.caption, pixels: pixels)
      entry.captionDate = photo.takenAt
      entry.badge = size == .medium ? WidgetBadge(kind: .memories) : nil
      entry.rows = rows
      entry.relevance = 1
      return entry
    }
    return WidgetTimelinePlan(entries: entries, reload: .atEnd)
  }
}

/// What the writer does with today's memories.
public enum ShelfMemories {
  /// The first photo of each memory, in their order, then the second of each, and so on: every memory has its photo on the shelf
  /// however many the first one has.
  public static func interleaved<T>(_ memories: [[T]], count: Int) -> [T] {
    var out: [T] = [], round = 0
    while out.count < count, memories.contains(where: { $0.count > round }) {
      for memory in memories where memory.count > round && out.count < count { out.append(memory[round]) }
      round += 1
    }
    return out
  }

  /// Days since 1970 of `date`'s day in `zone`.
  public static func day(_ date: Date, in zone: TimeZone) -> Int {
    let seconds = date.timeIntervalSince1970 + Double(zone.secondsFromGMT(for: date))
    return Int((seconds / 86_400).rounded(.down))
  }

  /// The lane was fetched on another day than today (or never): the first background run after midnight fetches it again.
  public static func isStale(fetchedOn fetched: Int?, now: Date, in zone: TimeZone) -> Bool {
    fetched.map { $0 != day(now, in: zone) } ?? true
  }
}
