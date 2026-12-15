import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Albums: read from the database, changed on the server, and then in the database. Leaving a screen ends nothing. Nothing is kept
/// for later: what the server could not be asked failed.
public final class SyncedAlbums: AlbumsPort {
  private struct Running {
    let id: Int
    let albums: Set<RemoteId>
    /// What was asked for: the very same thing is not begun twice.
    let what: any Hashable & Sendable
    let task: any Sendable
    let end: @Sendable () async -> Void
  }

  private struct State {
    var next = 0
    var running: [Running] = []
  }

  private let sessions: any SessionPort
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let db: CoreDatabase
  private let read: DatabaseAlbums
  private let uploads: any CollectionUploads
  /// The server has more to say: a space shows an album by what was synced, and other people's changes came with it.
  private let onChanged: @Sendable () -> Void
  private let log: any AppLog
  private let step: Int
  private let state = Mutex(State())

  public init(
    _ sessions: any SessionPort, _ db: CoreDatabase, uploads: any CollectionUploads = NoCollectionUploads(), log: any AppLog,
    step: Int = 500, transport: @escaping @Sendable (Session) -> any HTTPTransport, onChanged: @escaping @Sendable () -> Void
  ) {
    self.sessions = sessions
    self.transport = transport
    self.db = db
    self.uploads = uploads
    self.onChanged = onChanged
    self.log = log
    self.step = step
    read = DatabaseAlbums(db, session: sessions.state) { log.error("albums", "cannot be read", $0) }
  }

  // MARK: Reading

  public func albums() -> AsyncStream<AlbumsState> { read.albums() }
  public func album(_ id: RemoteId) -> AsyncStream<AlbumDetails?> { read.album(id) }
  public func rows(of album: RemoteId) async throws -> Set<RowKey> { try await read.rows(of: album) }
  public func albums(with asset: RemoteId) async throws -> [Album] { try await read.albums(with: asset) }
  public func users() async throws -> [AlbumUser] { try await read.users() }
  public func refs(_ rows: [RowKey]) async throws -> [AssetRef] { try await read.refs(rows) }

  public func spaceLinks(of album: RemoteId) async throws -> [AlbumSpaceLink] {
    guard let session = sessions.now else { throw AppError.unauthorized }
    let found = Mutex<[AlbumSpaceLink]>([])
    let server = AlbumServer(transport: transport(session))
    let outcome = try await sessions.run(session, work: { try await server.spaceLinks(album) }) { links in found.withLock { $0 = links } }
    if outcome == .dropped { throw AppError.unauthorized }
    return found.withLock { $0 }
  }

  // MARK: Changing

  public func start(_ change: AlbumChange) -> Task<AlbumResult, Never> {
    inTurn(change.albums, change) { [self] session in
      guard let session else { return AlbumResult(error: .unauthorized) }
      let result = await Changing(self, session).change(change)
      note(change.name, result.error)
      // Where the server refused, what is here may be out of date.
      if result.error.map(AlbumServer.isAboutOne) ?? true || result.created != nil { onChanged() }
      return result
    }
  }

  public func add(_ photos: [AssetRef], to album: RemoteId) -> Task<AddResult, Never> {
    inTurn([album], Adding(album: album, rows: photos.map(\.row))) { [self] session in
      guard let session else { return AddResult(left: photos, error: .unauthorized) }
      var result = await Changing(self, session).add(photos, to: album)
      result.error = result.error ?? (result.left.isEmpty ? nil : .gone)
      note("add", result.error)
      if !result.added.isEmpty { onChanged() }
      return result
    }
  }

  public func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never> {
    inTurn([album], Removing(album: album, assets: assets)) { [self] session in
      guard let session else { return RemoveResult(failed: Dictionary(assets.map { ($0, .unauthorized) }) { a, _ in a }, error: .unauthorized) }
      let result = await Changing(self, session).remove(assets, from: album)
      note("remove", result.error)
      // Nobody waits for the sync: what was removed is gone here already (`space_sync_remote_album.service.dart`).
      if !result.removed.isEmpty { onChanged() }
      return result
    }
  }

  private struct Adding: Hashable { let album: RemoteId, rows: [RowKey] }
  private struct Removing: Hashable { let album: RemoteId, assets: [RemoteId] }

  private func note(_ name: String, _ error: AppError?) {
    switch error {
    case nil: break
    case let .bug(cause): log.error("albums", "\(name) failed", cause)
    case let error?: log.warning("albums", "\(name): \(error)")
    }
  }

  /// What is about the same album waits for what is under way; the very same thing is under way already, if nothing came after it.
  private func inTurn<T: Sendable>(
    _ albums: Set<RemoteId>, _ what: some Hashable & Sendable, _ work: @escaping @Sendable (Session?) async -> T
  ) -> Task<T, Never> {
    // The session that asked, even if it is over by the time this runs.
    let session = sessions.now
    return state.withLock { state in
      func same(_ other: any Hashable & Sendable) -> Bool { AnyHashable(other) == AnyHashable(what) }
      let before = state.running.filter { !$0.albums.isDisjoint(with: albums) || albums.isEmpty && same($0.what) }
      if let last = before.last, same(last.what), let task = last.task as? Task<T, Never> { return task }
      state.next += 1
      let id = state.next, ends = before.map(\.end)
      let task = Task.detached { [self] in
        for end in ends { await end() }
        let result = await work(session)
        self.state.withLock { $0.running.removeAll { $0.id == id } }
        return result
      }
      state.running.append(Running(id: id, albums: albums, what: what, task: task) { _ = await task.value })
      return task
    }
  }

  /// What one change does with the server and the database.
  private struct Changing {
    let owner: SyncedAlbums
    let session: Session
    let server: AlbumServer

    init(_ owner: SyncedAlbums, _ session: Session) {
      self.owner = owner
      self.session = session
      server = AlbumServer(transport: owner.transport(session))
    }

    private var viewer: RemoteId { session.account.userId }

    func change(_ change: AlbumChange) async -> AlbumResult {
      let server = server, viewer = viewer
      switch change {
      case let .create(name, description, assets, device): return await create(name, description, assets, device)
      case let .edit(album, edit): return await self.edit(album, edit)
      case let .delete(album):
        return AlbumResult(error: await gone { try await server.delete(album) } patch: { try $0.patchAlbumDeleted(album) })
      case let .leave(album):
        return AlbumResult(error: await gone { try await server.removeUser(album, viewer) } patch: { try $0.patchAlbumLeft(album) })
      case let .addUsers(album, users):
        return AlbumResult(error: await attempt { try await server.addUsers(album, users) } patch: { tx, _ in
          try tx.patchAlbumUsersAdded(album, users, role: "editor")
        })
      case let .removeUser(album, user):
        return AlbumResult(error: await attempt { try await server.removeUser(album, user) } patch: { tx, _ in
          try tx.patchAlbumUserRemoved(album, user)
        })
      case let .unlink(space, album):
        return AlbumResult(error: await gone { try await server.unlink(space: space, album: album) } patch: {
          try $0.patchAlbumUnlinked(space: space, album: album)
        })
      }
    }

    private func create(_ name: String, _ description: String, _ assets: [RemoteId], _ device: [DeviceKey]) async -> AlbumResult {
      let server = server, viewer = viewer, made = Mutex<RemoteId?>(nil)
      let name = name.trimmed, description = description.trimmed
      let error = await attempt { try await server.create(name, description, assets) } patch: { tx, album in
        guard let album else { return }
        made.withLock { $0 = album.id }
        try tx.patchAlbumCreated(album, owner: viewer, assets)
      }
      let album = made.withLock { $0 }
      if error != nil || device.isEmpty { return AlbumResult(error: error, created: album) }
      // Without knowing the album its photos could only be uploaded by themselves.
      let taken = if let album { await owner.uploads.request(device, into: .album(album)) } else { Set<DeviceKey>() }
      return AlbumResult(created: album, notUploading: Set(device).subtracting(taken).count)
    }

    private func edit(_ album: RemoteId, _ edit: AlbumEdit) async -> AlbumResult {
      var edit = edit
      edit.name = edit.name?.trimmed
      edit.description = edit.description?.trimmed
      let server = server, sent = edit, isDated = Mutex(true)
      let error = await attempt { try await server.edit(album, sent) } patch: { tx, made in
        if let date = sent.createdAt, let made, made != date { isDated.withLock { $0 = false } }
        try tx.patchAlbum(
          album, name: sent.name, description: sent.description, createdAt: sent.createdAt.map { made ?? $0 }, order: sent.order?.rawValue,
          isActivityEnabled: sent.isActivityEnabled, cover: sent.cover, isPinned: sent.isPinned
        )
      }
      return AlbumResult(error: error ?? (isDated.withLock { $0 } ? nil : .unsupported))
    }

    func add(_ photos: [AssetRef], to album: RemoteId) async -> AddResult {
      let remote = unique(photos.compactMap(\.remote))
      let device = unique(photos.filter { $0.remote == nil }.compactMap(\.device))
      let server = server
      let answer = await inSteps(remote) { try await server.add($0, to: album) } patch: { try $0.patchAddedToAlbum(album, $1) }
      var result = AddResult(added: answer.done, already: answer.already, failed: answer.failed, error: answer.first)
      // What cannot be put there is not worth uploading for it: it would only fail later, out of sight.
      let isRefused = !remote.isEmpty && answer.done.isEmpty && answer.already.isEmpty && answer.whole
      let taken = device.isEmpty || isRefused ? [] : await owner.uploads.request(device, into: .album(album))
      result.uploading = device.filter { taken.contains($0) }
      result.left = photos.filter { photo in
        if let id = photo.remote { return answer.failed[id] != nil }
        return photo.device.map { !taken.contains($0) } ?? true
      }
      return result
    }

    func remove(_ assets: [RemoteId], from album: RemoteId) async -> RemoveResult {
      let server = server
      let answer = await inSteps(unique(assets)) { try await server.remove($0, from: album) } patch: { try $0.patchRemovedFromAlbum(album, $1) }
      return RemoveResult(removed: answer.done, failed: answer.failed, error: answer.first)
    }

    private struct Steps {
      var done: [RemoteId] = []
      var already: [RemoteId] = []
      var failed: [RemoteId: AppError] = [:]
      var first: AppError?
      /// The request itself failed, not some of its photos.
      var whole = false
    }

    private func inSteps(
      _ assets: [RemoteId], _ ask: @escaping @Sendable ([RemoteId]) async throws -> AlbumServer.Answer,
      patch: @escaping @Sendable (Transaction, [RemoteId]) throws -> Void
    ) async -> Steps {
      let all = Mutex(Steps())
      for start in stride(from: 0, to: assets.count, by: owner.step) {
        let part = Array(assets[start..<min(start + owner.step, assets.count)])
        let error = await attempt { try await ask(part) } patch: { tx, answer in
          try patch(tx, answer.done)
          all.withLock {
            $0.done += answer.done
            $0.already += answer.already
            $0.failed.merge(answer.failed) { a, _ in a }
            if let reason = part.lazy.compactMap({ answer.failed[$0] }).first { $0.first = $0.first ?? reason }
          }
        }
        if let error {
          all.withLock {
            $0.whole = true
            $0.first = $0.first ?? error
            for asset in assets[start...] { $0.failed[asset] = error }
          }
          break
        }
      }
      return all.withLock { $0 }
    }

    private func unique<T: Hashable>(_ all: [T]) -> [T] {
      var seen = Set<T>()
      return all.filter { seen.insert($0).inserted }
    }

    /// What somebody else has already done away with is as it was to be.
    private func gone(_ ask: @escaping @Sendable () async throws -> Void, patch: @escaping @Sendable (Transaction) throws -> Void) async -> AppError? {
      await attempt {
        do { try await ask() } catch AppError.gone {}
      } patch: { tx, _ in try patch(tx) }
    }

    /// Nil when the server did it. Nothing is written of a session that has ended, nor into another account's tables.
    private func attempt<T: Sendable>(
      _ ask: @escaping @Sendable () async throws -> T, patch: @escaping @Sendable (Transaction, T) throws -> Void
    ) async -> AppError? {
      do {
        let (db, account) = (owner.db, session.account)
        let outcome = try await owner.sessions.run(session, work: ask) { answer in
          try await db.write { if try $0.holdsAlbums(of: account) { try patch($0, answer) } }
        }
        return outcome == .committed ? nil : .unauthorized
      } catch let error as AppError {
        return error
      } catch is CancellationError {
        return .unauthorized
      } catch {
        return .bug(error)
      }
    }
  }
}

extension AlbumChange {
  fileprivate var albums: Set<RemoteId> {
    switch self {
    case .create: []
    case let .edit(album, _), let .delete(album), let .leave(album), let .addUsers(album, _), let .removeUser(album, _),
         let .unlink(_, album): [album]
    }
  }
}

extension SessionPort {
  fileprivate var now: Session? { if case let .active(session) = state.value { session } else { nil } }
}

extension String {
  fileprivate var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
