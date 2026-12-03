import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Where cleanup goes (spec coverage: LibraryCleanup Overview, Rewind, Queue, Year, Month, DayPhotos). "Show that day" is the
/// app's search (21), so it is a hook.
public enum CleanupRoute: Hashable, Sendable {
  case rewind(monthDay: Int)
  case queue(CleanupQueue)
  case year
  case month(Int)
}

/// Cleanup, for as long as someone is signed in. Outlives its pages; holds what they share: the remembered choices and what
/// was said last.
@MainActor @Observable
public final class CleanupFeature {
  @ObservationIgnored public var hooks = CleanupHooks()
  @ObservationIgnored public let ports: CleanupPorts
  @ObservationIgnored let strings: Strings
  public private(set) var prefs: CleanupPrefs
  /// Online now; screens that change the server are disabled without it, and say so.
  public private(set) var isOnline: Bool
  /// A day finished somewhere: the overview and the year read the calendar again, and the day turns green.
  public private(set) var finishedDays: [Int] = []

  public init(_ ports: CleanupPorts, strings: Strings) {
    self.ports = ports
    self.strings = strings
    prefs = CleanupPrefs(saved: ports.loadPrefs())
    isOnline = ports.isOnline()
  }

  var words: CleanupWords { CleanupWords(strings) }

  /// Asked at the moment something would be sent: the stream may not have told yet.
  var reachable: Bool { isOnline && ports.isOnline() }

  /// Until cancelled.
  public func follow() async {
    for await online in ports.online() where online != isOnline { isOnline = online }
  }

  func change(_ body: (inout CleanupPrefs) -> Void) {
    var next = prefs
    body(&next)
    guard next != prefs else { return }
    prefs = next
    ports.savePrefs(next.saved)
  }

  func dayFinished(_ monthDay: Int) { finishedDays.append(monthDay) }

  /// A session of single photos: a date's rewind, or a queue of photos.
  public func session(_ target: CleanupTarget) -> SessionModel? {
    guard let user = ports.user(), target.queue != .bursts, target.queue != .duplicates else { return nil }
    return SessionModel(self, target, user: user)
  }

  public func series(_ queue: CleanupQueue) -> SeriesModel? {
    guard let user = ports.user(), queue == .bursts || queue == .duplicates else { return nil }
    return SeriesModel(self, queue, user: user)
  }

  public func overview() -> OverviewModel { OverviewModel(self) }
  public func year() -> YearModel { YearModel(self) }
}

/// Sheets are presented for a photo.
extension CleanupAsset: Identifiable {}

extension CleanupTarget {
  /// The rewind's date.
  public var date: Int? { if case let .rewind(day) = self { day } else { nil } }
}
