import CoreModel
import UITimeline

/// Where the viewer is opened from: the place its actions act in, the origin that decides what it offers and the bars
/// it has. A photo of the trash opens with Restore, one of an album with View in timeline.
public struct ViewerOpening: Hashable, Sendable {
  public var place: ActionPlace
  public var origin: ViewerActionContext.Origin

  /// `origin` for a page with no surface of its own, such as a folder; otherwise the place's.
  public init(_ place: ActionPlace, origin: ViewerActionContext.Origin? = nil) {
    self.place = place
    self.origin = origin ?? Self.origin(place.surface)
  }

  /// The main timeline.
  public static let main = ViewerOpening(ActionPlace(.photos))

  /// A photo a link names, such as a widget's: over the main timeline, but with Flutter's `TimelineOrigin.deepLink`, which
  /// offers View in timeline (immich-33001).
  public static let deepLink = ViewerOpening(ActionPlace(.photos), origin: .deepLink)

  /// One of the Library's lists.
  public static func list(_ list: LibraryList) -> ViewerOpening {
    let surface: ActionSurface = switch list {
    case .favorites: .favorites
    case .videos: .videos
    case .recentlyAdded: .recentlyAdded
    case .recentlyTaken: .recentlyTaken
    case .archive: .archive
    case .trash: .trash
    }
    return ViewerOpening(ActionPlace(surface))
  }

  public var kind: ViewerSurfaceKind {
    switch origin {
    case .trash: .trash
    case .locked: .locked
    default: .normal
    }
  }

  /// What the viewer is told of where it was opened from.
  public func context(_ context: ViewerActionContext) -> ViewerActionContext {
    var context = context
    context.origin = origin
    return context
  }

  /// Flutter's `TimelineOrigin`: these are named, every other page is `other`.
  private static func origin(_ surface: ActionSurface) -> ViewerActionContext.Origin {
    switch surface {
    case .photos: .main
    case .trash: .trash
    case .locked: .locked
    case .archive: .archive
    case .deviceAlbum: .deviceAlbum
    default: .other
    }
  }
}
