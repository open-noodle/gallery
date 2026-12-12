import CoreAPI
import CoreModel
import CoreREST
import Foundation
import GalleryStrings
import Observation
import Synchronization

// What the app needs to show cleanup in the Library: the probe, kept for the session, the row's line, and the marks' folder
// cleared with the account.

extension ServerFacts {
  /// Unknown until the version was read: nothing is asked of a server nobody knows yet.
  public var cleanupKind: CleanupServerKind {
    guard let version else { return .unknown }
    return CleanupServerKind(version: (version.major, version.minor, version.patch), declaredSyncTypes: features?.syncRequestTypes)
  }
}

/// The probe (12.9) for one session. A lasting answer is kept; one that failed, or came before the server was known, is asked
/// again the next time (Flutter's `refreshIfFailed` when the Library opens). Two asking at once share one request.
public final class CleanupProbe: Sendable {
  private let server: any CleanupServer
  private let kind: @Sendable () -> CleanupServerKind
  private let asked = Mutex<Task<CleanupSupport, Never>?>(nil)

  public init(_ server: any CleanupServer, kind: @escaping @Sendable () -> CleanupServerKind) {
    self.server = server
    self.kind = kind
  }

  public func support() async -> CleanupSupport {
    let task = asked.withLock { asked in
      if let asked { return asked }
      let server = server, kind = kind()
      let made = Task { await CleanupSupport.probe(kind, server) }
      asked = made
      return made
    }
    let answer = await task.value
    if answer == .unknown || answer.asksAgain { asked.withLock { if $0 == task { $0 = nil } } }
    return answer
  }
}

/// The Library's row (`library_cleanup_button.dart`): there only when the probe found cleanup, with today's count under it.
@MainActor @Observable
public final class CleanupLibraryEntry {
  public private(set) var isShown = false
  /// "5 photos from 2 years"; nil while it loads.
  public private(set) var summary: String?
  /// The row's line: "Today: 5 photos from 2 years", or the sentence alone when no photo was taken on this date, as Flutter.
  public private(set) var line: String?
  @ObservationIgnored private let feature: CleanupFeature

  public init(_ feature: CleanupFeature) { self.feature = feature }

  /// When the Library opens: the probe again if it failed, then today's count.
  public func refresh() async {
    let ports = feature.ports
    guard case let .supported(probed) = await ports.support() else {
      isShown = false
      return
    }
    isShown = true
    // The probe's calendar may be of another day, or older than a finished one.
    let calendar = feature.reachable ? (try? await ports.server.calendar()) ?? probed : probed
    let day = monthDay(ports.today())
    guard let photos = calendar.day(day)?.assetCount, photos > 0 else {
      summary = feature.strings(S.cleanup_banner_empty)
      line = summary
      return
    }
    // A line that cannot be read keeps the one before.
    guard feature.reachable, let years = try? await ports.server.years(day) else { return }
    let counted = feature.strings(
      S.cleanup_banner_photos_years, ["photos": .number(years.reduce(0) { $0 + $1.count }), "years": .number(years.count)])
    summary = counted
    line = feature.strings(S.cleanup_library_today, ["summary": .text(counted)])
  }
}

/// Pending marks are the account's: they go when it signs out.
public func clearCleanupMarks(_ folder: URL) -> SessionEndHook {
  SessionEndHook { _, reason in
    guard reason.clears.contains(.remoteTables), FileManager.default.fileExists(atPath: folder.path) else { return }
    try FileManager.default.removeItem(at: folder)
  }
}
