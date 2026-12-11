import CoreAPI
import CoreBackup
import CoreHTTP
import CoreModel
import CoreREST
import FeatureCleanup
import Foundation
import GalleryImages
import Synchronization

/// Everything of an account that its session's end clears (Android 4.4, rule 9). What is made after the session manager is
/// asked for when the hooks run; nil means there is nothing of it yet.
public struct SessionEndParts: Sendable {
  /// `clearSyncedData` of the database and its server cache: only the app sees the implementations (spec 4.1).
  public var syncedData: SessionEndHook
  /// The pictures' folder, and the faces' folder in it.
  public var pictureFolder: URL
  public var faceFolder: URL
  public var pictures: @Sendable () -> LibraryPictures?
  public var cookies: ProxyCookies
  public var downloads: @Sendable () -> PhotoDownloads?
  public var journal: Journal
  public var handedOver: @Sendable () -> (any BackgroundUploads)?
  public var cleanupMarks: URL
  public var extensionUploads: @Sendable () -> ExtensionUploads?
  /// `endSharing`: only CoreBackup builds on what the share extension sees (spec 4.1).
  public var sharing: SessionEndHook
  /// Clears the widgets' shelf and has them draw again; nil without the app group. Only the widgets see their module.
  public var widgets: (@Sendable () async throws -> Void)?
  public var forgetPin: @Sendable (AccountKey) -> Void
  /// What is made after the session manager and joins its end once it is.
  public var later: SessionEndLater

  public init(
    syncedData: SessionEndHook, pictureFolder: URL, faceFolder: URL, pictures: @escaping @Sendable () -> LibraryPictures?,
    cookies: ProxyCookies, downloads: @escaping @Sendable () -> PhotoDownloads?, journal: Journal,
    handedOver: @escaping @Sendable () -> (any BackgroundUploads)?, cleanupMarks: URL,
    extensionUploads: @escaping @Sendable () -> ExtensionUploads?, sharing: SessionEndHook,
    widgets: (@Sendable () async throws -> Void)?, forgetPin: @escaping @Sendable (AccountKey) -> Void,
    later: SessionEndLater = SessionEndLater()
  ) {
    self.syncedData = syncedData
    self.pictureFolder = pictureFolder
    self.faceFolder = faceFolder
    self.pictures = pictures
    self.cookies = cookies
    self.downloads = downloads
    self.journal = journal
    self.handedOver = handedOver
    self.cleanupMarks = cleanupMarks
    self.extensionUploads = extensionUploads
    self.sharing = sharing
    self.widgets = widgets
    self.forgetPin = forgetPin
    self.later = later
  }
}

/// One end hook for what is made after the session manager: its hooks are fixed when it is restored. What joins is cleared at
/// every end, before the next account can sign in; at the start that finishes an ended one, nothing has joined yet and nothing of
/// the kind is held either. Every part runs even when one fails, and the end fails with the first.
public final class SessionEndLater: Sendable {
  private let parts = Mutex<[SessionEndHook]>([])

  public init() {}

  public func add(_ part: SessionEndHook) { parts.withLock { $0.append(part) } }

  public var hook: SessionEndHook {
    SessionEndHook { account, end in
      var first: (any Error)?
      for part in self.parts.withLock({ $0 }) {
        do { try await part.onEnd(account, end) } catch { first = first ?? error }
      }
      if let first { throw first }
    }
  }
}

/// The steps of a session's end, in the order they run. Each clears only what the end's `clears` says; a step that fails stops
/// none of the others, and all of them run again at the next start (`SessionManager`).
public func sessionEndHooks(_ parts: SessionEndParts) -> [SessionEndHook] {
  [
    parts.syncedData,
    clearPictures(parts),
    SessionEndHook { _, _ in try parts.cookies.clear() },
    SessionEndHook { try await parts.downloads()?.hook.onEnd($0, $1) },
    endBackup(parts.journal),
    SessionEndHook { account, end in
      if let uploads = parts.handedOver() { try await endHandedOver(parts.journal, uploads).onEnd(account, end) }
    },
    clearCleanupMarks(parts.cleanupMarks),
    endExtensionUploads(parts.extensionUploads),
    parts.sharing,
    clearWidgets(parts),
    SessionEndHook { account, end in if end.clears.contains(.pin) { parts.forgetPin(account) } },
    parts.later.hook,
  ]
}

/// The account's pictures and faces on this device.
private func clearPictures(_ parts: SessionEndParts) -> SessionEndHook {
  SessionEndHook { _, reason in
    guard reason.clears.contains(.caches) else { return }
    let files = FileManager.default
    if files.fileExists(atPath: parts.faceFolder.path) { try files.removeItem(at: parts.faceFolder) }
    if let pictures = parts.pictures() { return await pictures.clear() }
    // Of a session that ended before the process did: nothing uses them yet.
    if files.fileExists(atPath: parts.pictureFolder.path) { try files.removeItem(at: parts.pictureFolder) }
  }
}

/// Before whoever signs in next: the shelf, its pictures and which albums widgets asked for (`AccountData.widgetCredentials`).
private func clearWidgets(_ parts: SessionEndParts) -> SessionEndHook {
  SessionEndHook { _, reason in
    guard let clear = parts.widgets, reason.clears.contains(.widgetCredentials) else { return }
    try await clear()
  }
}
