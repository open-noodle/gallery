import CoreGraphics
import CoreModel
import Foundation

/// What a random widget is set to (35.1). Nil in a widget's settings is all photos, as in Flutter.
public enum WidgetChoice: Hashable, Sendable {
  case all, favorites
  case album(RemoteId)

  var key: ShelfKey {
    switch self {
    case .all: .all
    case .favorites: .favorites
    case let .album(id): .album(id)
    }
  }
}

/// What a widget says instead of a photo. Each is a key of the extension's strings.
public enum WidgetMessage: String, Hashable, Sendable, CaseIterable {
  case signedOut = "widget_signed_out"
  case noPhotos = "no_assets_to_show"
  case albumEmpty = "widget_album_empty"
  case albumMissing = "widget_album_missing"
  case albumWaiting = "widget_album_waiting"
  case unreachable = "widget_unreachable_ios"
}

public struct WidgetEntryPlan: Hashable, Sendable {
  public var date: Date
  public var photo: ShelfPhoto?
  public var caption: String?
  public var message: WidgetMessage?
  /// Pixels the picture is decoded to fill.
  public var pixels: CGSize
  /// Where a tap goes; nil opens the app as it is, the sign-in when nobody is signed in.
  public var link: URL? { photo?.link.url }
}

public struct WidgetTimelinePlan: Hashable, Sendable {
  public enum Reload: Hashable, Sendable {
    /// When the last photo has had its time, as Flutter's widgets do (35.3).
    case atEnd
    case after(Date)
    /// The app reloads it when it writes the shelf.
    case never
  }

  public var entries: [WidgetEntryPlan]
  public var reload: Reload
  /// An album the app should prepare.
  public var wish: RemoteId?
}

/// The timelines of both widgets, from what is on the shelf. Photos change every 20 minutes, 12 at most, in an order that changes
/// with each timeline.
public enum WidgetPlanner {
  public static let step: TimeInterval = 20 * 60
  public static let most = 12
  /// A message is looked at again after this; the app also reloads the widgets whenever it writes.
  public static let retry: TimeInterval = 60 * 60

  public static func random(
    _ choice: WidgetChoice?, showAlbumName: Bool, shelf: Shelf?, pixels: CGSize, now: Date, seed: UInt64
  ) -> WidgetTimelinePlan {
    guard let shelf else { return message(.signedOut, pixels, now, reload: .never) }
    let choice = choice ?? .all
    var wish: RemoteId?
    if case let .album(id) = choice {
      wish = id
      guard let album = shelf.albums.first(where: { $0.id == id }) else { return message(.albumMissing, pixels, now) }
      guard let set = shelf[.album(id)] else { return message(.albumWaiting, pixels, now, reload: .never, wish: id) }
      let caption = showAlbumName ? album.name : nil
      if set.photos.isEmpty { return message(set.isIncomplete ? .unreachable : .albumEmpty, pixels, now, wish: id) }
      return photos(set.photos, caption: { _ in caption }, pixels, now, seed, wish: wish)
    }
    guard let set = shelf[choice.key], !set.photos.isEmpty else {
      return message(shelf[choice.key]?.isIncomplete == true ? .unreachable : .noPhotos, pixels, now)
    }
    return photos(set.photos, caption: { _ in nil }, pixels, now, seed, wish: nil)
  }

  /// Today's memories in their order, with their titles (35.2); without any, random photos of all.
  public static func memories(shelf: Shelf?, pixels: CGSize, now: Date, seed: UInt64) -> WidgetTimelinePlan {
    guard let shelf else { return message(.signedOut, pixels, now, reload: .never) }
    guard let set = shelf[.memories], !set.photos.isEmpty else {
      return random(.all, showAlbumName: false, shelf: shelf, pixels: pixels, now: now, seed: seed)
    }
    let shown = Array(set.photos.prefix(most))
    let entries = shown.enumerated().map { at, photo in
      WidgetEntryPlan(date: now.addingTimeInterval(Double(at) * step), photo: photo, caption: photo.caption, pixels: pixels)
    }
    return WidgetTimelinePlan(entries: entries, reload: .atEnd)
  }

  private static func photos(
    _ all: [ShelfPhoto], caption: (ShelfPhoto) -> String?, _ pixels: CGSize, _ now: Date, _ seed: UInt64, wish: RemoteId?
  ) -> WidgetTimelinePlan {
    var random = SplitMix(seed)
    let shown = all.shuffled(using: &random).prefix(most)
    let entries = shown.enumerated().map { at, photo in
      WidgetEntryPlan(date: now.addingTimeInterval(Double(at) * step), photo: photo, caption: caption(photo), pixels: pixels)
    }
    return WidgetTimelinePlan(entries: entries, reload: .atEnd, wish: wish)
  }

  private static func message(
    _ message: WidgetMessage, _ pixels: CGSize, _ now: Date, reload: WidgetTimelinePlan.Reload? = nil, wish: RemoteId? = nil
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
