import CoreAPI
import CoreGraphics
import CoreModel
import CoreREST
import Foundation

/// What spaces know of the app around them.
public struct SpacesStatus: Hashable, Sendable {
  public var context: SpaceContext
  public var isSyncing = false
  /// A whole stream has arrived: what is not here is not there.
  public var hasSynced = false

  public init(_ context: SpaceContext, isSyncing: Bool = false, hasSynced: Bool = false) {
    self.context = context
    self.isSyncing = isSyncing
    self.hasSynced = hasSynced
  }

  /// Nothing is offered until the server is known to have spaces.
  public static let unknown = SpacesStatus(SpaceContext(isOnline: false))

  /// Photos of a space may only not have arrived yet: a banner, not an empty space (`sync_status_banner.dart`).
  public var isFirstLoad: Bool { !hasSynced && isSyncing }
}

/// What spaces need of the app.
public struct SpacesPorts: Sendable {
  public let spaces: any SpacesPort
  public let timelines: any TimelinePort
  public let uploads: any CollectionUploads
  public let settings: AppSettingsPort
  /// Who is signed in, now.
  public let viewer: @Sendable () -> RemoteId?
  /// Now and after every change.
  public let status: @Sendable () -> AsyncStream<SpacesStatus>
  /// Asks the server what is new, and returns when that is here.
  public let sync: @Sendable () async -> Void
  /// Somebody's picture, if they have one.
  public let portrait: @Sendable (AlbumUser) async -> CGImage?
  /// The albums of a space and their folders. Without them, nothing leads to them.
  public let spaceAlbums: (any SpaceAlbumsPort)?
  public var personRules: SpacePersonRuleCalls?
  public var face: @Sendable (RemoteId) async -> CGImage? = { _ in nil }

  public init(
    spaces: any SpacesPort, timelines: any TimelinePort, uploads: any CollectionUploads = NoCollectionUploads(), settings: AppSettingsPort,
    viewer: @escaping @Sendable () -> RemoteId?, status: @escaping @Sendable () -> AsyncStream<SpacesStatus>,
    sync: @escaping @Sendable () async -> Void, portrait: @escaping @Sendable (AlbumUser) async -> CGImage? = { _ in nil },
    spaceAlbums: (any SpaceAlbumsPort)? = nil
  ) {
    self.spaceAlbums = spaceAlbums
    self.spaces = spaces
    self.timelines = timelines
    self.uploads = uploads
    self.settings = settings
    self.viewer = viewer
    self.status = status
    self.sync = sync
    self.portrait = portrait
  }

  /// As the app has them.
  public init(
    spaces: any SpacesPort, timelines: any TimelinePort, uploads: any CollectionUploads = NoCollectionUploads(), settings: AppSettingsPort,
    session: LiveValue<SessionState>, link: LiveValue<ServerLink?>, facts: LiveValue<ServerFacts>, sync: any SyncStatusPort,
    portrait: @escaping @Sendable (AlbumUser) async -> CGImage? = { _ in nil }, spaceAlbums: (any SpaceAlbumsPort)? = nil,
    personRules: SpacePersonRuleCalls? = nil, face: @escaping @Sendable (RemoteId) async -> CGImage? = { _ in nil }
  ) {
    self.init(
      spaces: spaces, timelines: timelines, uploads: uploads, settings: settings,
      viewer: { if case let .active(now) = session.value { now.account.userId } else { nil } },
      status: { Self.status(link, facts, settings.state, sync.status) }, sync: { _ = await sync.sync() }, portrait: portrait,
      spaceAlbums: spaceAlbums
    )
    self.personRules = personRules
    self.face = face
  }

  static func status(
    _ link: LiveValue<ServerLink?>, _ facts: LiveValue<ServerFacts>, _ settings: LiveValue<AppSettings>, _ sync: LiveValue<SyncStatus>
  ) -> AsyncStream<SpacesStatus> {
    let (stream, put) = AsyncStream.makeStream(of: SpacesStatus.self, bufferingPolicy: .bufferingNewest(1))
    let tell: @Sendable () -> Void = {
      let context = SpaceContext(facts.value.capabilities, readOnly: settings.value.readOnly, isOnline: link.value?.isAvailable == true)
      put.yield(SpacesStatus(context, isSyncing: sync.value.isRunning, hasSynced: sync.value.completedAt != nil))
    }
    let tasks = [
      Task { for await _ in link.values() { tell() } }, Task { for await _ in facts.values() { tell() } },
      Task { for await _ in settings.values() { tell() } }, Task { for await _ in sync.values() { tell() } },
    ]
    put.onTermination = { _ in Task.detached { tasks.forEach { $0.cancel() } } }
    return stream
  }
}
