import CoreAPI
import GalleryImages
import CoreGraphics
import CoreModel
import Foundation

// What cleanup (39) needs of the app. The rules are CoreModel's (`CleanupSession`, `CleanupSeriesSession`); this module
// only shows them and asks the user.

/// What a photo's details sheet adds to what its card knows. Either half may be missing: the sheet then shows less, not an
/// error (`cleanup_details_sheet.dart`).
public struct CleanupPhotoDetails: Hashable, Sendable {
  public var camera: String?
  public var lens: String?
  /// "ƒ/1.8 · 1/120 · 4.2 mm · ISO 100"
  public var exposure: String?
  public var people: [String] = []
  /// Nil when they could not be read: no row at all, as on web.
  public var albums: [String]?
  public var place: String?

  public init(
    camera: String? = nil, lens: String? = nil, exposure: String? = nil, people: [String] = [], albums: [String]? = nil,
    place: String? = nil
  ) {
    self.camera = camera
    self.lens = lens
    self.exposure = exposure
    self.people = people
    self.albums = albums
    self.place = place
  }
}

/// The overview's figures and the trash, beside the sessions' own calls.
public protocol CleanupFigures: Sendable {
  /// Without filters on the overview.
  func count(_ queue: CleanupQueue, _ filters: CleanupFilters?) async throws -> CleanupCount
  /// A card's picture.
  func cover(_ queue: CleanupQueue) async throws -> CleanupAsset?
  func trash() async throws -> CleanupCount
  /// Empties it for good. Throws when the server would not.
  func emptyTrash() async throws
  func details(_ id: String) async -> CleanupPhotoDetails
}

public enum CleanupPictureSize: Hashable, Sendable {
  /// A tile.
  case thumbnail
  /// About a screen.
  case preview
}

/// Where a cleanup was opened from, and what the app does for it.
@MainActor
public struct CleanupHooks {
  /// "Open in library": the viewer on this photo. Back returns to the same card.
  public var openInLibrary: ((CleanupAsset) -> Void)?
  /// "Show that day": every photo of that wall-clock day, in search (21).
  public var showDay: ((CalendarDay) -> Void)?
  /// Something to say: a toast with an undo where there is one.
  public var say: (String, (@MainActor () -> Void)?) -> Void = { _, _ in }
  /// Photos went to the trash, came back or were stacked: the timeline should look again.
  public var changed: () -> Void = {}
  /// What the server trashed, by asset id: their copies on this device go too, the system asking first.
  public var trashedOnServer: ([String]) -> Void = { _ in }

  public init() {}
}

/// What cleanup needs of the app.
public struct CleanupPorts: Sendable {
  public let server: any CleanupServer
  public let figures: any CleanupFigures
  /// Pending marks, as they are made.
  public let store: any CleanupStore
  /// Who is signed in now; nil signs every screen out.
  public let user: @Sendable () -> String?
  /// The server's answer to the probe (12.9), which the overview shows without asking again.
  public let support: @Sendable () async -> CleanupSupport
  /// Read when applying: with it off, trash is for good.
  public let trashEnabled: @Sendable () -> Bool
  public let isOnline: @Sendable () -> Bool
  /// Now and after every change.
  public let online: @Sendable () -> AsyncStream<Bool>
  /// Today in the device's zone, read again for each screen: a trip moves today with the user.
  public let today: @Sendable () -> CalendarDay
  public let picture: @Sendable (CleanupAsset, CleanupPictureSize) async -> CGImage?
  /// A video to play on its card (owner's request 2026-12-05), as the viewer plays it; nil where the app has none.
  public let video: (@Sendable (CleanupAsset) async -> PlayableVideo?)?
  /// `CleanupPrefs.saved`, kept by the app (Flutter's StoreKey 90007).
  public let loadPrefs: @Sendable () -> String?
  public let savePrefs: @Sendable (String) -> Void

  public init(
    server: any CleanupServer, figures: any CleanupFigures, store: any CleanupStore, user: @escaping @Sendable () -> String?,
    support: @escaping @Sendable () async -> CleanupSupport, trashEnabled: @escaping @Sendable () -> Bool,
    isOnline: @escaping @Sendable () -> Bool, online: @escaping @Sendable () -> AsyncStream<Bool>,
    today: @escaping @Sendable () -> CalendarDay = { CleanupPorts.today(in: .autoupdatingCurrent) },
    picture: @escaping @Sendable (CleanupAsset, CleanupPictureSize) async -> CGImage?,
    video: (@Sendable (CleanupAsset) async -> PlayableVideo?)? = nil,
    loadPrefs: @escaping @Sendable () -> String?, savePrefs: @escaping @Sendable (String) -> Void
  ) {
    self.server = server
    self.figures = figures
    self.store = store
    self.user = user
    self.support = support
    self.trashEnabled = trashEnabled
    self.isOnline = isOnline
    self.online = online
    self.today = today
    self.picture = picture
    self.video = video
    self.loadPrefs = loadPrefs
    self.savePrefs = savePrefs
  }

  public static func today(in zone: TimeZone, at now: Date = Date()) -> CalendarDay {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let parts = calendar.dateComponents([.year, .month, .day], from: now)
    return CalendarDay(year: parts.year ?? 2000, month: parts.month ?? 1, day: parts.day ?? 1)
  }

  /// A stream of one that follows a live value.
  public static func online(_ value: LiveValue<Bool>) -> @Sendable () -> AsyncStream<Bool> { { value.values() } }
}
