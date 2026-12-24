import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// The albums of a space and their folders: read from the database, changed on the server, and then in the database. They go
/// in turn with the space's other changes. Photos go in and out through the albums' own port, which knows both kinds of album.
public final class SyncedSpaceAlbums: SpaceAlbumsPort {
  private let spaces: SyncedSpaces
  private let albums: any AlbumsPort

  public init(_ spaces: SyncedSpaces, albums: any AlbumsPort) {
    self.spaces = spaces
    self.albums = albums
  }

  // MARK: Reading

  public func albums(of space: RemoteId) -> AsyncStream<SpaceAlbumsState> { spaces.read.albumsAndFolders(of: space) }

  public func linkable(into space: RemoteId) async throws -> [Album] {
    let linked = try await spaces.read.linked(into: space)
    for await state in spaces.others.albums() {
      switch state {
      case .loading: continue
      case .failed: throw AppError.bug(CancellationError())
      case let .ready(all):
        return linkableAlbums(all, linked: linked).sorted {
          let order = utf16Order($0.name.lowercased(), $1.name.lowercased())
          return order != 0 ? order < 0 : utf16Order("\($0.id)", "\($1.id)") < 0
        }
      }
    }
    return []
  }

  public func rows(inAlbum album: RemoteId) async throws -> Set<RowKey> { try await spaces.others.rows(of: album) }
  public func refs(_ rows: [RowKey]) async throws -> [AssetRef] { try await spaces.others.refs(rows) }

  public func add(_ photos: [AssetRef], to album: RemoteId, in _: RemoteId) -> Task<AddResult, Never> { albums.add(photos, to: album) }
  public func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never> { albums.remove(assets, from: album) }

  // MARK: Changing

  public func start(_ change: SpaceAlbumChange) -> Task<SpaceAlbumResult, Never> {
    spaces.inTurn(change.space, change) { [self] session in
      guard let session else { return SpaceAlbumResult(error: .unauthorized) }
      let result = await perform(change, session)
      spaces.note(change.name, result.error)
      if result.error.map(SpaceServer.isAboutOne) ?? true { spaces.onChanged() }
      return result
    }
  }

  private func perform(_ change: SpaceAlbumChange, _ session: Session) async -> SpaceAlbumResult {
    let changing = SyncedSpaces.Changing(spaces, session)
    let server = SpaceAlbumServer(transport: spaces.transport(session)), viewer = session.account.userId, now = spaces.now()
    func attempt(_ ask: @escaping @Sendable () async throws -> Void, patch: @escaping @Sendable (Transaction) throws -> Void) async -> AppError? {
      await changing.attempt(ask) { tx, _ in try patch(tx) }
    }
    switch change {
    case let .link(space, albums, folder):
      return await link(albums, space, folder, changing, server, viewer, now)
    case let .createAlbum(space, name, folder):
      let made = await albums.start(.create(name: name)).value
      guard made.error == nil else { return SpaceAlbumResult(error: made.error) }
      // Made, and its answer could not be read: it is there, and only the next sync says which it is.
      guard let album = made.created else { return SpaceAlbumResult(error: .unreachable, wasMade: true) }
      var result = await link([album], space, folder, changing, server, viewer, now)
      result.created = album
      result.wasMade = true
      return result
    case let .unlink(space, album):
      // What somebody else unlinked already is as it was to be.
      return SpaceAlbumResult(error: await attempt {
        do { try await server.unlink(album, from: space) } catch AppError.gone {}
      } patch: { try $0.patchAlbumUnlinked(space: space, album: album) })
    case let .showInSpace(space, album, show):
      return SpaceAlbumResult(error: await attempt { try await server.showInSpace(album, in: space, show) } patch: {
        try $0.patchAlbumShownInSpace(space: space, album: album, show)
      })
    case let .showInMyTimeline(space, album, show):
      return SpaceAlbumResult(error: await attempt { try await server.showInMyTimeline(album, in: space, show) } patch: {
        try $0.patchAlbumShownInTimeline(space: space, album: album, of: viewer, show)
      })
    case let .createFolder(space, typed, parent):
      guard let name = spaceFolderName(typed) else { return SpaceAlbumResult(error: .validation(nil)) }
      let made = Mutex<RemoteId?>(nil)
      let error = await changing.attempt { try await server.createFolder(in: space, name: name, parent: parent) } patch: { tx, folder in
        guard let folder else { return }
        made.withLock { $0 = folder.id }
        try tx.patchFolderCreated(folder.id, space: space, parent: parent, name: folder.name, at: folder.createdAt ?? now)
      }
      return SpaceAlbumResult(error: error, created: made.withLock { $0 })
    case let .renameFolder(space, folder, typed):
      guard let name = spaceFolderName(typed) else { return SpaceAlbumResult(error: .validation(nil)) }
      return SpaceAlbumResult(error: await attempt { try await server.renameFolder(folder, in: space, name: name) } patch: {
        try $0.patchFolderRenamed(folder, name: name)
      })
    case let .moveFolder(space, folder, parent):
      return SpaceAlbumResult(error: await attempt { try await server.moveFolder(folder, in: space, parent: parent) } patch: {
        try $0.patchFolderMoved(folder, parent: parent)
      })
    case let .deleteFolder(space, folder):
      return SpaceAlbumResult(error: await attempt { try await server.deleteFolder(folder, in: space) } patch: { try $0.patchFolderDeleted(folder) })
    case let .moveAlbum(space, album, folder):
      return SpaceAlbumResult(error: await attempt { try await server.moveAlbum(album, in: space, folder: folder) } patch: {
        try $0.patchAlbumMoved(space: space, album: album, folder: folder)
      })
    }
  }

  /// One after the other; the first refusal stops the rest (`space_album_actions.dart`).
  private func link(
    _ albums: [RemoteId], _ space: RemoteId, _ folder: RemoteId?, _ changing: SyncedSpaces.Changing, _ server: SpaceAlbumServer,
    _ viewer: RemoteId, _ now: Int64
  ) async -> SpaceAlbumResult {
    var result = SpaceAlbumResult()
    for album in albums {
      let error = await changing.attempt { try await server.link(album, to: space, folder: folder) } patch: { tx, _ in
        try tx.patchAlbumLinked(space: space, album: album, folder: folder, by: viewer, at: now)
      }
      if let error {
        result.error = error
        break
      }
      result.linked.append(album)
    }
    return result
  }
}
