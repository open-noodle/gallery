import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Spaces: read from the database, changed on the server, and then in the database. Leaving a screen ends nothing. Nothing is kept
/// for later: what the server could not be asked failed, and nothing was written for it.
public final class SyncedSpaces: SpacesPort {
  private struct Running {
    let id: Int
    let space: RemoteId?
    /// What was asked for: the very same thing is not begun twice.
    let what: any Hashable & Sendable
    let task: any Sendable
    let end: @Sendable () async -> Void
  }

  private struct State {
    var next = 0
    var running: [Running] = []
  }

  let sessions: any SessionPort
  let transport: @Sendable (Session) -> any HTTPTransport
  let db: CoreDatabase
  let read: DatabaseSpaces
  let others: DatabaseAlbums
  let uploads: any CollectionUploads
  /// The server has more to say: other people's changes come with the sync it asks for.
  let onChanged: @Sendable () -> Void
  let log: any AppLog
  let now: @Sendable () -> Int64
  private let state = Mutex(State())

  public init(
    _ sessions: any SessionPort, _ db: CoreDatabase, uploads: any CollectionUploads = NoCollectionUploads(), log: any AppLog,
    now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
    transport: @escaping @Sendable (Session) -> any HTTPTransport, onChanged: @escaping @Sendable () -> Void
  ) {
    self.sessions = sessions
    self.transport = transport
    self.db = db
    self.uploads = uploads
    self.onChanged = onChanged
    self.log = log
    self.now = now
    read = DatabaseSpaces(db, session: sessions.state) { log.error("spaces", "cannot be read", $0) }
    others = DatabaseAlbums(db, session: sessions.state)
  }

  // MARK: Reading

  public func spaces() -> AsyncStream<SpacesState> { read.spaces() }
  public func space(_ id: RemoteId) -> AsyncStream<Space?> { read.space(id) }
  public func albums(of space: RemoteId) -> AsyncStream<[SpaceAlbumCard]> { read.albums(of: space) }
  public func rows(of space: RemoteId) async throws -> Set<RowKey> { try await read.rows(of: space) }
  public func users() async throws -> [AlbumUser] { try await others.users() }
  public func refs(_ rows: [RowKey]) async throws -> [AssetRef] { try await others.refs(rows) }

  public func refresh(_ space: RemoteId?) async -> AppError? {
    guard let session = sessions.now else { return .unauthorized }
    let changing = Changing(self, session), server = changing.server
    if let space {
      // Not the viewer's any more, or never: what was said of it goes.
      return await changing.attempt { () async throws -> SpaceNews? in
        do { return try await server.space(space) } catch AppError.forbidden { return nil } catch AppError.gone { return nil }
      } patch: { tx, news in
        try changing.news(tx) { all in
          let before = all.first { $0.id == space }
          all.removeAll { $0.id == space }
          // One space's answer has no last contributor; the list's stays.
          if var news {
            news.lastContributor = news.lastContributor ?? before?.lastContributor
            all.append(news)
          }
        }
      }
    }
    return await changing.attempt { try await server.spaces() } patch: { tx, news in try changing.news(tx) { $0 = news } }
  }

  // MARK: Changing

  public func start(_ change: SpaceChange) -> Task<SpaceResult, Never> {
    inTurn(change.space, change) { [self] session in
      guard let session else { return SpaceResult(error: .unauthorized) }
      let result = await Changing(self, session).change(change)
      note(change.name, result.error)
      // Where the server refused, what is here may be out of date.
      if case .viewed = change {} else if result.error.map(SpaceServer.isAboutOne) ?? true { onChanged() }
      return result
    }
  }

  public func add(_ photos: [AssetRef], to space: RemoteId) -> Task<AddResult, Never> {
    inTurn(space, Adding(space: space, rows: photos.map(\.row))) { [self] session in
      guard let session else { return AddResult(left: photos, error: .unauthorized) }
      var result = await Changing(self, session).add(photos, to: space)
      result.error = result.error ?? (result.left.isEmpty ? nil : .gone)
      note("add", result.error)
      if !result.added.isEmpty { onChanged() }
      return result
    }
  }

  public func remove(_ assets: [RemoteId], from space: RemoteId) -> Task<SpaceRemoval, Never> {
    inTurn(space, Removing(space: space, assets: assets)) { [self] session in
      guard let session else { return SpaceRemoval(error: .unauthorized) }
      let result = await Changing(self, session).remove(assets, from: space)
      note("remove", result.error)
      if !result.removed.isEmpty { onChanged() }
      return result
    }
  }

  private struct Adding: Hashable { let space: RemoteId, rows: [RowKey] }
  private struct Removing: Hashable { let space: RemoteId, assets: [RemoteId] }

  func note(_ name: String, _ error: AppError?) {
    switch error {
    case nil: break
    case let .bug(cause): log.error("spaces", "\(name) failed", cause)
    case let error?: log.warning("spaces", "\(name): \(error)")
    }
  }

  /// What is about the same space waits for what is under way; the very same thing is under way already, if nothing came after it.
  func inTurn<T: Sendable>(
    _ space: RemoteId?, _ what: some Hashable & Sendable, _ work: @escaping @Sendable (Session?) async -> T
  ) -> Task<T, Never> {
    // The session that asked, even if it is over by the time this runs.
    let session = sessions.now
    return state.withLock { state in
      func same(_ other: any Hashable & Sendable) -> Bool { AnyHashable(other) == AnyHashable(what) }
      let before = state.running.filter { space != nil && $0.space == space || same($0.what) }
      if let last = before.last, same(last.what), let task = last.task as? Task<T, Never> { return task }
      state.next += 1
      let id = state.next, ends = before.map(\.end)
      let task = Task.detached { [self] in
        for end in ends { await end() }
        let result = await work(session)
        self.state.withLock { $0.running.removeAll { $0.id == id } }
        return result
      }
      state.running.append(Running(id: id, space: space, what: what, task: task) { _ = await task.value })
      return task
    }
  }

  /// What one change does with the server and the database.
  struct Changing: Sendable {
    let owner: SyncedSpaces
    let session: Session
    let server: SpaceServer

    init(_ owner: SyncedSpaces, _ session: Session) {
      self.owner = owner
      self.session = session
      server = SpaceServer(transport: owner.transport(session))
    }

    var viewer: RemoteId { session.account.userId }

    func change(_ change: SpaceChange) async -> SpaceResult {
      let server = server, viewer = viewer, now = owner.now()
      switch change {
      case let .create(name, description, color): return await create(name.trimmed, description.trimmed, color)
      case let .edit(space, edit):
        var sent = edit
        sent.name = edit.name?.trimmed
        sent.description = edit.description?.trimmed
        let final = sent
        let error = await attempt { try await server.edit(space, final) } patch: { tx, _ in
          try tx.patchSpace(space, name: final.name, description: final.description, color: final.color.map { "\($0)" }, cover: final.cover)
        }
        // The list read last showed the old cover: the next one opens with the cards just written.
        if error == nil, final.cover != nil { owner.read.forgetLast() }
        return SpaceResult(error: error)
      case let .delete(space): return SpaceResult(error: await gone(space) { try await server.delete(space) })
      case let .leave(space): return SpaceResult(error: await gone(space) { try await server.removeMember(space, viewer) })
      case let .showInTimeline(space, show):
        return SpaceResult(error: await attempt { try await server.showInTimeline(space, show) } patch: { tx, _ in
          try tx.patchShownInTimeline(space, viewer: viewer, show)
        })
      case let .prefer(space, preference, on):
        // Not synced: it is kept with what else only the server says.
        return SpaceResult(error: await attempt { try await server.prefer(space, preference, on) } patch: { tx, _ in
          try news(tx) { all in
            guard let i = all.firstIndex(where: { $0.id == space }), let n = all[i].members.firstIndex(where: { $0.user == viewer }) else { return }
            all[i].members[n].preferences = (all[i].members[n].preferences ?? [:]).merging([preference.rawValue: on]) { $1 }
          }
        })
      case let .viewed(space):
        return SpaceResult(error: await attempt { try await server.viewed(space) } patch: { tx, _ in
          try news(tx) { all in for i in all.indices where all[i].id == space { all[i].newPhotos = 0 } }
        })
      case let .addMembers(space, users):
        var result = SpaceResult()
        for user in users {
          let error = await attempt { try await server.addMember(space, user) } patch: { tx, answer in
            try tx.patchMemberAdded(space, user, role: answer.role, joinedAt: answer.joinedAt ?? now)
          }
          if let error {
            result.error = error
            break
          }
          result.done.append(user)
        }
        return result
      case let .removeMember(space, user):
        return SpaceResult(error: await attempt { try await server.removeMember(space, user) } patch: { tx, _ in
          try tx.patchMemberRemoved(space, user)
        })
      case let .setRole(space, user, role):
        return SpaceResult(error: await attempt { try await server.setRole(space, user, role) } patch: { tx, _ in
          try tx.patchMemberRole(space, user, role: role.rawValue)
        })
      case let .permit(space, permission, allowed):
        if let error = await attempt({ try await server.permit(space, permission, allowed) }, patch: { _, _ in }) {
          return SpaceResult(error: error)
        }
        // What editors may do now is the server's to work out.
        _ = await owner.refresh(space)
        return SpaceResult()
      }
    }

    private func create(_ name: String, _ description: String, _ color: SpaceColor?) async -> SpaceResult {
      let server = server, viewer = viewer, now = owner.now(), made = Mutex<RemoteId?>(nil)
      let error = await attempt { try await server.create(name, description, color) } patch: { tx, space in
        guard let space else { return }
        made.withLock { $0 = space.id }
        try tx.patchSpaceCreated(space, owner: viewer, joinedAt: now)
      }
      return SpaceResult(error: error, created: made.withLock { $0 })
    }

    func add(_ photos: [AssetRef], to space: RemoteId) async -> AddResult {
      let remote = unique(photos.compactMap(\.remote))
      let device = unique(photos.filter { $0.remote == nil }.compactMap(\.device))
      let server = server
      var result = AddResult()
      // Each request is all or nothing.
      for start in stride(from: 0, to: remote.count, by: maxSpaceAssets) {
        let part = Array(remote[start..<min(start + maxSpaceAssets, remote.count)])
        if let error = await attempt({ try await server.add(part, to: space) }, patch: { tx, _ in try tx.patchAddedToSpace(space, part) }) {
          result.error = error
          for asset in remote[start...] { result.failed[asset] = error }
          break
        }
        result.added += part
      }
      // What cannot be put there is not worth uploading for it: it would only fail later, out of sight.
      let isRefused = !remote.isEmpty && result.added.isEmpty
      let taken = device.isEmpty || isRefused ? [] : await owner.uploads.request(device, into: .space(space))
      result.uploading = device.filter { taken.contains($0) }
      result.left = photos.filter { photo in
        if let id = photo.remote { return result.failed[id] != nil }
        return photo.device.map { !taken.contains($0) } ?? true
      }
      return result
    }

    func remove(_ assets: [RemoteId], from space: RemoteId) async -> SpaceRemoval {
      let assets = unique(assets), server = server
      let said = Mutex<[RemoteId]?>(nil)
      let error = await attempt { try await server.remove(assets, from: space) } patch: { tx, answer in
        // A server that does not say which: the next sync does.
        said.withLock { $0 = answer }
        try tx.patchRemovedFromSpace(space, answer ?? [])
      }
      if let error { return SpaceRemoval(error: error) }
      guard let removed = said.withLock({ $0 }) else { return SpaceRemoval(removed: assets) }
      let gone = Set(removed), left = assets.filter { !gone.contains($0) }
      if left.isEmpty { return SpaceRemoval(removed: removed) }
      let names = Mutex<[String]?>(nil)
      if let error = await attempt({ try await server.albumsHolding(left, in: space) }, patch: { _, found in names.withLock { $0 = found } }) {
        owner.log.warning("spaces", "the albums that hold photos of a space: \(error)")
      }
      return SpaceRemoval(removed: removed, kept: left.count, albums: names.withLock { $0 })
    }

    /// What somebody else has already done away with is as it was to be. Either way it is not the viewer's any more.
    private func gone(_ space: RemoteId, _ ask: @escaping @Sendable () async throws -> Void) async -> AppError? {
      await attempt {
        do { try await ask() } catch AppError.gone {}
      } patch: { tx, _ in
        try tx.patchSpaceGone(space)
        try news(tx) { $0.removeAll { $0.id == space } }
      }
    }

    /// What the server said of every space, changed by `body`.
    func news(_ tx: Transaction, _ body: (inout [SpaceNews]) -> Void) throws {
      let account = session.account
      var all = SpaceNews.decode(try tx.read { try $0.serverDocument(SpaceNews.cacheKey, of: account) })
      body(&all)
      try tx.setServerDocument(SpaceNews.cacheKey, of: account, to: SpaceNews.encode(all), now: owner.now())
    }

    private func unique<T: Hashable>(_ all: [T]) -> [T] {
      var seen = Set<T>()
      return all.filter { seen.insert($0).inserted }
    }

    /// Nil when the server did it. Nothing is written of a session that has ended, nor into another account's tables.
    func attempt<T: Sendable>(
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

extension SessionPort {
  fileprivate var now: Session? { if case let .active(session) = state.value { session } else { nil } }
}

extension String {
  fileprivate var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
