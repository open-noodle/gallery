import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Device albums to server albums (32), as `SyncLinkedAlbumService` does it: `manageLinkedAlbums` is `link`, `syncLinkedAlbums`
/// the second half of `organize`. What uploads afterwards goes into the albums as a follow-up of the upload (CoreBackup).
///
/// Only ever creates albums and adds photos: nothing here deletes an album, takes a photo out of one, or changes the photo
/// library. One pass at a time; leaving a screen ends none.
public final class LinkedAlbums: DeviceAlbumSync {
  private let sessions: any SessionPort
  private let db: CoreDatabase
  private let transport: @Sendable (Session) -> any HTTPTransport
  /// A sync brings what was made and added.
  private let onChanged: @Sendable () -> Void
  private let log: any AppLog
  private let steps: @Sendable (String) async -> Void
  private let step: Int
  private let last = Mutex<Task<Void, Never>?>(nil)

  public init(
    _ sessions: any SessionPort, _ db: CoreDatabase, log: any AppLog, step: Int = 500,
    steps: @escaping @Sendable (String) async -> Void = { _ in },
    transport: @escaping @Sendable (Session) -> any HTTPTransport, onChanged: @escaping @Sendable () -> Void
  ) {
    self.sessions = sessions
    self.db = db
    self.log = log
    self.step = step
    self.steps = steps
    self.transport = transport
    self.onChanged = onChanged
  }

  public func link() async -> AlbumSyncOutcome { await alone { await self.pass(adding: false) } }

  public func organize() async -> AlbumSyncOutcome { await alone { await self.pass(adding: true) } }

  /// After the one before it: two passes at once would make two albums of one name.
  private func alone(_ work: @escaping @Sendable () async -> AlbumSyncOutcome) async -> AlbumSyncOutcome {
    let task = last.withLock { last in
      let before = last
      let task = Task { () -> AlbumSyncOutcome in
        await before?.value
        return await work()
      }
      last = Task { _ = await task.value }
      return task
    }
    return await task.value
  }

  private func pass(adding: Bool) async -> AlbumSyncOutcome {
    guard case let .active(session) = sessions.state.value else { return .notPossible(.signedOut) }
    var result = AlbumSyncResult()
    do {
      if adding, try await !db.read({ try $0.isComplete(session) }) { return .notPossible(.checking) }
      let chosen = try await db.read { try $0.chosenDeviceAlbums(session.account) }
      if chosen.isEmpty { return .done(result) }
      let server = AlbumServer(transport: transport(session)), me = session.account.userId
      // The server's list and not the synced one: an album made just before the process ended is found, not made twice.
      var owned = try await server.owned(by: me)
      var targets: [(album: ChosenDeviceAlbum, remote: RemoteId)] = []
      for album in chosen {
        if let linked = album.linked, owned.contains(where: { $0.id == linked }) {
          targets.append((album, linked))
          continue
        }
        if let named = Self.newest(named: album.name, in: owned) {
          guard try await write(session, { try $0.linkAlbum(session.account, album.id, to: named) }) else {
            return .notPossible(.signedOut)
          }
          result.linked += 1
          targets.append((album, named))
          continue
        }
        do {
          guard let made = try await create(session, server, album) else { return .notPossible(.signedOut) }
          owned.append(made)
          result.created += 1
          targets.append((album, made.id))
        } catch let error as AppError where AlbumServer.isAboutOne(error) {
          log.warning("linked albums", "an album could not be made", error)
          result.failed += 1
        }
      }
      if adding {
        for (album, remote) in targets {
          switch try await add(session, server, album, remote) {
          case nil: return .notPossible(.signedOut)
          case let added?: result.added += added
          }
        }
      }
    } catch let error as AppError {
      if result != AlbumSyncResult() { onChanged() }
      switch error {
      case .offline: return .notPossible(.offline)
      case .unauthorized: return .notPossible(.signedOut)
      default:
        log.warning("linked albums", "stopped", error)
        return .failed(error)
      }
    } catch is CancellationError {
      return .notPossible(.signedOut)
    } catch {
      log.error("linked albums", "failed", error)
      return .failed(.bug(error))
    }
    if result.created + result.linked + result.added > 0 { onChanged() }
    return .done(result)
  }

  /// The newest of that name, as Flutter's `getByName`. Names are the same when their UTF-16 units are, as in Dart.
  static func newest(named name: String, in owned: [AlbumServer.Owned]) -> RemoteId? {
    owned.filter { utf16Order($0.name, name) == 0 }
      .max { a, b in a.createdAt != b.createdAt ? a.createdAt < b.createdAt : a.id.description < b.id.description }?.id
  }

  /// Nil when the session ended; the album may have been made all the same, and the next pass finds it by its name.
  private func create(_ session: Session, _ server: AlbumServer, _ album: ChosenDeviceAlbum) async throws -> AlbumServer.Owned? {
    let made = Mutex<NewAlbum?>(nil), viewer = session.account.userId
    await steps("album create: before")
    let outcome = try await sessions.run(session, work: { try await server.create(album.name, "", []) }) { [db, steps] new in
      await steps("album create: after")
      guard let new else { throw AppError.unreachable }
      made.withLock { $0 = new }
      // A session's commit never starts once it is over.
      try await db.write { tx in
        // Shown at once, where the tables are this account's; the link either way.
        if try tx.holdsAlbums(of: session.account) { try tx.patchAlbumCreated(new, owner: viewer, []) }
        try tx.linkAlbum(session.account, album.id, to: new.id)
      }
    }
    guard outcome == .committed, let new = made.withLock({ $0 }) else { return nil }
    return AlbumServer.Owned(id: new.id, name: album.name, createdAt: new.createdAt)
  }

  /// How many were put in, or nil when the session ended. An album the server refuses is not the user's any more: unlinked.
  private func add(_ session: Session, _ server: AlbumServer, _ album: ChosenDeviceAlbum, _ remote: RemoteId) async throws -> Int? {
    guard let missing = try await db.read({ try $0.missing(session, from: album.id, in: remote) }) else { return 0 }
    var added = 0
    for start in stride(from: 0, to: missing.count, by: step) {
      let part = Array(missing[start..<min(start + step, missing.count)])
      let done = Mutex(0)
      do {
        await steps("album add: before")
        let outcome = try await sessions.run(session, work: { try await server.add(part, to: remote) }) { [db, steps] answer in
          await steps("album add: after")
          done.withLock { $0 = answer.done.count }
          try await db.write { tx in
            if try tx.holdsAlbums(of: session.account) { try tx.patchAddedToAlbum(remote, answer.done + answer.already) }
          }
        }
        if outcome == .dropped { return nil }
      } catch let error as AppError where AlbumServer.isAboutOne(error) {
        log.warning("linked albums", "an album that is not there any more: unlinked", error)
        _ = try await write(session) { try $0.unlinkAlbum(session.account, remote: remote) }
        return added
      }
      added += done.withLock { $0 }
    }
    return added
  }

  /// False when the session ended.
  private func write(_ session: Session, _ body: @escaping @Sendable (Transaction) throws -> Void) async throws -> Bool {
    try await sessions.run(session, work: {}) { [db] in
      try await db.write { try body($0) }
    } == .committed
  }
}
