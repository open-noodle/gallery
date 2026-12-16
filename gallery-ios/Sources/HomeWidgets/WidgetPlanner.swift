import CoreGraphics
import CoreModel
import Foundation

/// What a widget says instead of a photo. Each is a key of the extension's strings.
public enum WidgetMessage: String, Hashable, Sendable, CaseIterable {
  case signedOut = "widget_signed_out"
  case noPhotos = "no_assets_to_show"
  case albumEmpty = "widget_album_empty"
  case albumMissing = "widget_album_missing"
  case albumWaiting = "widget_album_waiting"
  case unreachable = "widget_unreachable_ios"
  case spaceMissing = "widget_space_missing"
  /// What the widget shows is not on the shelf yet: the app writes it at its next run.
  case waiting = "widget_photos_waiting"
  case noSpaces = "spaces_empty_title"
  case backupWaiting = "widget_backup_open_app"
  case spaceEmpty = "widget_space_empty"
  case personMissing = "widget_person_missing"
  case personEmpty = "widget_person_empty"
  case birthdaysWaiting = "widget_birthdays_waiting"
  case birthdaysMissing = "widget_birthdays_missing"
  case cleanupWaiting = "widget_cleanup_waiting"
  case cleanupUnavailable = "widget_cleanup_unavailable"
}

public struct WidgetEntryPlan: Hashable, Sendable {
  public var date: Date
  public var photo: ShelfPhoto?
  /// Its first line: the place, the collection's name or a memory's title.
  public var caption: String?
  public var message: WidgetMessage?
  /// Pixels the picture is decoded to fill.
  public var pixels: CGSize
  /// When it was taken (`yyyy-MM-dd`), said as month and year under the caption.
  public var captionDate: String?
  /// Whose it is, for someone else's photo of a Space.
  public var from: String?
  public var badge: WidgetBadge?
  /// Previous, shuffle and next.
  public var controls = false
  /// Memories listed beside or under it, each by its first photo, in their order.
  public var rows: [ShelfPhoto] = []
  /// How much the system should put it forward (a Smart Stack); nil says nothing.
  public var relevance: Float?
  /// Where a tap goes; nil opens the app as it is, the sign-in when nobody is signed in.
  public var link: URL? { photo?.link.url }
}

public struct WidgetTimelinePlan: Hashable, Sendable {
  public enum Reload: Hashable, Sendable {
    /// When the last photo has had its time, as Flutter's widgets do.
    case atEnd
    case after(Date)
    /// The app reloads it when it writes the shelf.
    case never
  }

  public var entries: [WidgetEntryPlan]
  public var reload: Reload
  /// A source the app should prepare.
  public var wish: WidgetSource?
}

/// The timelines of both widgets, from what is on the shelf. Photos change every 20 minutes, 12 at most. Their order is the
/// widget's state's, not the clock's: built again, a timeline goes on where it was (`specs/2026-12-15-native-widgets-design.md`,
/// "Widget state"; the shared cases are `fixtures/widgets/plans.json`'s).
public enum WidgetPlanner {
  public static let step: TimeInterval = 20 * 60
  public static let most = 12
  /// A message is looked at again after this; the app also reloads the widgets whenever it writes.
  public static let retry: TimeInterval = 60 * 60

  /// A photo frame: all photos (`nil`), favorites, or a collection. Any other source, or one this account does not have, is
  /// not found: never all photos.
  public static func random(
    _ source: WidgetSource?, showAlbumName: Bool, shelf contents: ShelfContents, pixels: CGSize, now: Date, state: WidgetState
  ) -> WidgetTimelinePlan {
    let shelf: Shelf
    switch contents {
    case .signedOut: return message(.signedOut, pixels, now, reload: .never)
    case .waiting: return message(.albumWaiting, pixels, now)
    case let .ready(ready): shelf = ready
    }
    let source = source ?? .all
    switch source {
    case .all, .favorites:
      let key = source.shelfKey!
      guard let set = shelf[key], !set.photos.isEmpty else {
        return message(shelf[key]?.isIncomplete == true ? .unreachable : .noPhotos, pixels, now)
      }
      return photos(set.photos, caption: nil, pixels, now, state, wish: nil)
    case .album, .space, .person, .spacePerson:
      guard let key = source.shelfKey, let collection = shelf.collection(source) else { return message(.albumMissing, pixels, now) }
      guard let set = shelf[key] else { return message(.albumWaiting, pixels, now, reload: .never, wish: source) }
      if set.photos.isEmpty { return message(set.isIncomplete ? .unreachable : .albumEmpty, pixels, now, wish: source) }
      return photos(set.photos, caption: showAlbumName ? collection.name : nil, pixels, now, state, wish: source)
    case .memories, .spaces, .birthdays, .backup, .cleanup, .feed, .place, .unknown:
      return message(.albumMissing, pixels, now)
    }
  }

  /// Today's memories in their order, with their titles; without any, random photos of all.
  public static func memories(shelf contents: ShelfContents, pixels: CGSize, now: Date, state: WidgetState) -> WidgetTimelinePlan {
    guard case let .ready(shelf) = contents, let set = shelf[.memories], !set.photos.isEmpty else {
      return random(.all, showAlbumName: false, shelf: contents, pixels: pixels, now: now, state: state)
    }
    let shown = Array(set.photos.prefix(most))
    let entries = shown.enumerated().map { at, photo in
      WidgetEntryPlan(date: now.addingTimeInterval(Double(at) * step), photo: photo, caption: photo.caption, pixels: pixels)
    }
    return WidgetTimelinePlan(entries: entries, reload: .atEnd)
  }

  /// The photo at each place of the state's sequence. The sequence goes through all of them in one order, then in another,
  /// each order shuffled from the seed and the round; the state's start and offset say which place shows now.
  private static func photos(
    _ all: [ShelfPhoto], caption: String?, _ pixels: CGSize, _ now: Date, _ state: WidgetState, wish: WidgetSource?
  ) -> WidgetTimelinePlan {
    let elapsed = max(0, Int64((now.timeIntervalSince1970 * 1000).rounded()) - state.start)
    let stepMillis = Int64(step * 1000)
    let steps = Int(elapsed / stepMillis)
    let first = state.offset + steps
    var rounds: [Int: [ShelfPhoto]] = [:]
    func photo(at place: Int) -> ShelfPhoto {
      // Rounded down, before the start too (an offset back).
      let round = place >= 0 ? place / all.count : -((all.count - 1 - place) / all.count)
      if rounds[round] == nil { rounds[round] = order(all, seed: state.seed &+ UInt64(bitPattern: Int64(round))) }
      return rounds[round]![place - round * all.count]
    }
    let entries = (0..<min(all.count, most)).map { at in
      let date = at == 0 ? now : Date(timeIntervalSince1970: Double(state.start + Int64(steps + at) * stepMillis) / 1000)
      return WidgetEntryPlan(date: date, photo: photo(at: first + at), caption: caption, pixels: pixels)
    }
    return WidgetTimelinePlan(entries: entries, reload: .atEnd, wish: wish)
  }

  /// Fisher-Yates from the last place down, with `SplitMix`: the same on both apps.
  static func order<T>(_ items: [T], seed: UInt64) -> [T] {
    var items = items, random = SplitMix(seed)
    var at = items.count - 1
    while at > 0 {
      items.swapAt(at, Int(random.next() % UInt64(at + 1)))
      at -= 1
    }
    return items
  }

  private static func message(
    _ message: WidgetMessage, _ pixels: CGSize, _ now: Date, reload: WidgetTimelinePlan.Reload? = nil, wish: WidgetSource? = nil
  ) -> WidgetTimelinePlan {
    WidgetTimelinePlan(
      entries: [WidgetEntryPlan(date: now, message: message, pixels: pixels)], reload: reload ?? .after(now.addingTimeInterval(retry)),
      wish: wish
    )
  }
}

/// The same order for the same seed, on every device.
struct SplitMix: RandomNumberGenerator {
  private var state: UInt64
  init(_ seed: UInt64) { state = seed }
  mutating func next() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }
}
