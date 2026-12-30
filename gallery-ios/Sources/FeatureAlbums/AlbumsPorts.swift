import CoreAPI
import CoreGraphics
import CoreModel
import CoreREST
import Foundation

/// What albums know of the app around them.
public struct AlbumsStatus: Hashable, Sendable {
  public var context: AlbumContext
  public var isSyncing = false
  /// A whole stream has arrived: what is not here is not there.
  public var hasSynced = false

  public init(_ context: AlbumContext, isSyncing: Bool = false, hasSynced: Bool = false) {
    self.context = context
    self.isSyncing = isSyncing
    self.hasSynced = hasSynced
  }

  public static let unknown = AlbumsStatus(AlbumContext(isOnline: false))
}

/// What albums need of the app.
public struct AlbumsPorts: Sendable {
  public let albums: any AlbumsPort
  public let timelines: any TimelinePort
  public let uploads: any CollectionUploads
  public let settings: AppSettingsPort
  public let tags: any AlbumTagsPort
  /// Now and after every change.
  public let status: @Sendable () -> AsyncStream<AlbumsStatus>
  /// Asks the server what is new, and returns when that is here.
  public let refresh: @Sendable () async -> Void
  /// Somebody's picture, if they have one.
  public let portrait: @Sendable (AlbumUser) async -> CGImage?

  public init(
    albums: any AlbumsPort, timelines: any TimelinePort, uploads: any CollectionUploads = NoCollectionUploads(), settings: AppSettingsPort,
    tags: any AlbumTagsPort = NoAlbumTags(), status: @escaping @Sendable () -> AsyncStream<AlbumsStatus>, refresh: @escaping @Sendable () async -> Void,
    portrait: @escaping @Sendable (AlbumUser) async -> CGImage? = { _ in nil }
  ) {
    self.albums = albums
    self.timelines = timelines
    self.uploads = uploads
    self.settings = settings
    self.tags = tags
    self.status = status
    self.refresh = refresh
    self.portrait = portrait
  }

  /// As the app has them.
  public init(
    albums: any AlbumsPort, timelines: any TimelinePort, uploads: any CollectionUploads = NoCollectionUploads(), settings: AppSettingsPort,
    tags: any AlbumTagsPort = NoAlbumTags(), link: LiveValue<ServerLink?>, facts: LiveValue<ServerFacts>, sync: any SyncStatusPort,
    portrait: @escaping @Sendable (AlbumUser) async -> CGImage? = { _ in nil }
  ) {
    self.init(
      albums: albums, timelines: timelines, uploads: uploads, settings: settings, tags: tags,
      status: { Self.status(link, facts, settings.state, sync.status) }, refresh: { _ = await sync.sync() }, portrait: portrait
    )
  }

  static func status(
    _ link: LiveValue<ServerLink?>, _ facts: LiveValue<ServerFacts>, _ settings: LiveValue<AppSettings>, _ sync: LiveValue<SyncStatus>
  ) -> AsyncStream<AlbumsStatus> {
    let (stream, put) = AsyncStream.makeStream(of: AlbumsStatus.self, bufferingPolicy: .bufferingNewest(1))
    let tell: @Sendable () -> Void = {
      let context = AlbumContext(facts.value.capabilities, readOnly: settings.value.readOnly, isOnline: link.value?.isAvailable == true)
      put.yield(AlbumsStatus(context, isSyncing: sync.value.isRunning, hasSynced: sync.value.completedAt != nil))
    }
    let tasks = [
      Task { for await _ in link.values() { tell() } }, Task { for await _ in facts.values() { tell() } },
      Task { for await _ in settings.values() { tell() } }, Task { for await _ in sync.values() { tell() } },
    ]
    put.onTermination = { _ in Task.detached { tasks.forEach { $0.cancel() } } }
    return stream
  }
}
