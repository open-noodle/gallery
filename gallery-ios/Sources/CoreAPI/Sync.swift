import CoreModel

/// What is known to be here of what the server has.
public struct SyncStatus: Sendable {
  public var isRunning = false
  /// Lines stored by the running sync.
  public var received = 0
  /// When a whole stream had last arrived, in this session (epoch milliseconds). Nil: what is missing may only not be here yet.
  public var completedAt: Int64?
  /// Parts of the server's data this version cannot read. They wait on the server for one that can: update the app.
  public var held: Set<String> = []
  /// One of `held` decides which of the user's own photos the server has, so nothing is planned for backup.
  public var holdsBackup = false
  /// Why the last sync did not finish. Nil while one runs and after one that did.
  public var error: AppError?

  public init() {}
}

extension SyncStatus: Equatable {
  public static func == (a: SyncStatus, b: SyncStatus) -> Bool {
    a.isRunning == b.isRunning && a.received == b.received && a.completedAt == b.completedAt && a.held == b.held
      && a.holdsBackup == b.holdsBackup && text(a.error) == text(b.error)
  }

  /// What a bug was caused by goes to the log and makes no other status.
  private static func text(_ error: AppError?) -> String? {
    if case .bug = error { "bug" } else { error.map { "\($0)" } }
  }
}

/// What the user chose on the server (Android spec 4.4, rule 10). A part the server does not know has the server's default.
public struct UserPreferences: Hashable, Sendable {
  public var folders = false
  public var memories = true
  public var people = true
  public var minimumFaces = 3
  public var ratings = false
  public var sharedLinks = true
  public var tags = false
  public var avatarColor = "primary"

  public init() {}
}

/// The server says which version it runs and which is the newest, as "5.12.0" or "5.12.0-rc.1".
public struct ServerRelease: Hashable, Sendable {
  public let running: String
  public let newest: String
  public init(running: String, newest: String) {
    self.running = running
    self.newest = newest
  }
}

public protocol SyncStatusPort: Sendable {
  var status: LiveValue<SyncStatus> { get }

  /// The signed-in user's preferences, as last synced. Nil while nobody is signed in or none have arrived.
  var preferences: LiveValue<UserPreferences?> { get }

  /// What the server last said about releases, in this session and since the start. Nil when it has not.
  var release: LiveValue<ServerRelease?> { get }

  /// Assets whose edit the server has finished, from now on, each once it is stored. For the editor that waits for it.
  func edited() -> AsyncStream<RemoteId>

  /// Waits for the running sync, or for one it starts. True when a whole stream arrived, see `SyncStatus.held`. False when the
  /// caller is cancelled, which ends no sync.
  func sync() async -> Bool

  /// Something changed on the server. Syncs soon, and once more when a sync is running.
  func request()

  /// Everything again: the server and this device disagree. What is here stays visible meanwhile.
  func resync() async -> Bool
}
