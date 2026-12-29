import CoreAPI
import CoreModel
import FeatureSpaces
import Foundation
import GalleryImages
import GalleryStrings
import SwiftUI
import UITimeline

/// Spaces over the bundled library, as a server of one's own would have them: `-spacesState empty|offline|arriving|failed|many|first`
/// shows the other states, `-refuse 1` a server that says no, `-spaceRole viewer|editor|owner` the viewer's role in them all,
/// `-noFolders 1` a Gallery without album folders, `-noSpaceAlbums 1` one without albums in spaces.
@MainActor final class BenchSpaces {
  let feature: SpacesFeature
  let library: BenchSpaceLibrary

  init(_ t: Timeline) {
    let library = BenchSpaceLibrary(t.account, t.index.snapshot)
    self.library = library
    let offline = library.state == "offline", first = library.state == "first" || library.state == "arriving"
    let ports = SpacesPorts(
      spaces: library, timelines: library, uploads: library, settings: AppSettingsPort(BenchMemoryStore()),
      viewer: { BenchSpaceLibrary.me },
      status: {
        AsyncStream { put in
          put.yield(SpacesStatus(
            SpaceContext(Capabilities(BenchSpaceLibrary.capabilities, loaded: true), isOnline: !offline), isSyncing: first, hasSynced: !first
          ))
        }
      },
      sync: { try? await Task.sleep(for: .seconds(1)) },
      spaceAlbums: BenchSpaceLibrary.capabilities.contains(.spaceAlbums) ? library : nil
    )
    feature = SpacesFeature(ports, BenchSpacePictures(t), strings: t.model.strings)
    feature.hooks.people = { _ in }
  }
}

private final class BenchSpacePictures: SpacePicturing {
  let thumbs: Thumbs
  private let details: FixtureDetails
  var tileDetails: (any TimelineDetails)? { details }

  init(_ t: Timeline) {
    thumbs = t.model.thumbs
    details = t.details
  }

  func listen(_: AnyObject, _: @escaping () -> Void) {}
}

/// Everything the ports need, in memory, after a moment. Every third photo is somebody else's.
final class BenchSpaceLibrary: SpacesPort, SpaceAlbumsPort, TimelinePort, CollectionUploads, @unchecked Sendable {
  static var capabilities: Set<Capability> {
    let defaults = UserDefaults.standard
    if defaults.bool(forKey: "noSpaceAlbums") { return [.sharedSpaces] }
    let albums: Set<Capability> = [.sharedSpaces, .spaceAlbums, .spaceAlbumHiding]
    return defaults.bool(forKey: "noFolders") ? albums : albums.union([.spaceAlbumFolders])
  }

  let state = UserDefaults.standard.string(forKey: "spacesState") ?? ""
  private let refuses = UserDefaults.standard.bool(forKey: "refuse")
  private let role = SpaceRole(rawValue: UserDefaults.standard.string(forKey: "spaceRole") ?? "") ?? .owner
  private let account: Account
  private let whole: IndexSnapshot
  private let lock = NSLock()
  private var all: [Space] = []
  private var photos: [RemoteId: Set<Int64>] = [:]
  private var linked: [RemoteId: [SpaceAlbum]] = [:]
  private var folders: [RemoteId: [SpaceAlbumFolder]] = [:]
  private var albumKeys: [RemoteId: Set<Int64>] = [:]
  /// The viewer's own albums that are in no space, for the link picker.
  private var own: [Album] = []
  private var waiting: [PendingUpload] = []
  private var listeners: [Int: @Sendable () -> Void] = [:]
  private var next = 0
  let hasTimelineSpace = LiveValue<Bool?>.fixed(true)

  private static func id(_ n: Int) -> RemoteId { RemoteId(high: 0x5000, low: UInt64(n)) }
  static let me = id(900)
  private let people = [
    AlbumUser(id: me, name: "Maria", email: "maria@example.com", color: "blue"), AlbumUser(id: id(901), name: "Anna", email: "anna@example.com", color: "pink"),
    AlbumUser(id: id(902), name: "Ben", email: "ben@example.com", color: "green"), AlbumUser(id: id(903), name: "Zoe", email: "zoe@example.com", color: "amber"),
    AlbumUser(id: id(904), name: "Yusuf", email: "yusuf@example.com", color: "purple"), AlbumUser(id: id(905), name: "Mia", email: "mia@example.com", color: "red"),
  ]

  init(_ account: Account, _ snapshot: IndexSnapshot) {
    self.account = account
    whole = snapshot
    guard state != "empty", state != "arriving" else { return }
    let names = ["Family", "Climbing club", "Grandma's garden", "The very long name of a space that goes on and on", "Empty"]
    let colors: [SpaceColor] = [.green, .orange, .pink, .blue, .gray]
    let total = state == "many" ? 120 : names.count
    for n in 0..<total {
      var keys = Set<Int64>()
      if n != 4 {
        for i in 0..<snapshot.count where Fixtures.photos[account.source(snapshot.key(i))].cluster % 3 == n % 3 { keys.insert(snapshot.key(i).low) }
      }
      photos[Self.id(n)] = keys
      let mine: SpaceRole = n == 1 ? .viewer : role
      var space = Space(id: Self.id(n), name: n < names.count ? names[n] : "Space \(n)", createdBy: mine == .owner ? Self.me : people[1].id)
      space.description = n == 0 ? "Everyone, every holiday." : ""
      space.color = colors[n % colors.count]
      space.createdAt = 1_700_000_000_000 + Int64(n) * 86_400_000
      space.lastActivityAt = space.createdAt + Int64(n % 4) * 3_600_000
      space.role = mine
      let others = Array(people[1...(1 + n % 5)])
      space.members = [SpaceMember(people[0], space.role)] + others.enumerated().map { SpaceMember($1, $0 == 0 && space.role != .owner ? .owner : .viewer) }
      space.newPhotos = n == 0 ? 12 : n == 2 ? 3 : 0
      space.lastContributor = n == 0 ? "Anna" : nil
      space.management = MemberManagement(canAddMembers: space.role == .owner, canChangeRoles: space.role == .owner)
      all.append(space)
      if n == 0 {
        let trips = SpaceAlbumFolder(id: Self.id(800), name: "Trips"), year = SpaceAlbumFolder(id: Self.id(801), name: "2024", parent: Self.id(800))
        folders[Self.id(n)] = [trips, year, SpaceAlbumFolder(id: Self.id(802), name: "Empty folder")]
        linked[Self.id(n)] = (0..<4).map { i in
          var album = SpaceAlbum(id: Self.id(700 + i), name: ["Summer", "Birthdays", "Hikes", "Alps"][i])
          album.showsInSpace = i != 2
          album.folder = [nil, nil, Self.id(800), Self.id(801)][i]
          album.linkedAt = 1_700_000_000_000 + Int64(i) * 86_400_000
          album.role = i == 1 ? .owner : nil
          let keys = (0..<snapshot.count).filter { $0 % (5 + i) == 0 }.prefix(10 * (i + 1)).map { snapshot.key($0).low }
          albumKeys[album.id] = Set(keys)
          return album
        }
      }
    }
    own = (0..<3).map { i in
      var album = Album(id: Self.id(750 + i), name: ["Dolomites", "Lisbon", "Garden"][i])
      album.role = i == 2 ? .editor : .owner
      album.photos = 4 * (i + 1)
      return album
    }
    for n in all.indices { count(n) }
  }

  // MARK: Reading

  private func change(_ body: () -> Void) {
    let told = lock.withLock {
      body()
      return Array(listeners.values)
    }
    told.forEach { $0() }
  }

  private func follow<T: Sendable>(_ read: @escaping @Sendable () -> T) -> AsyncStream<T> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { put in
      let id = lock.withLock {
        next += 1
        listeners[next] = { put.yield(read()) }
        return next
      }
      put.onTermination = { [weak self] _ in Task.detached { self?.forget(id) } }
      put.yield(read())
    }
  }

  private func forget(_ id: Int) { _ = lock.withLock { listeners.removeValue(forKey: id) } }

  private func count(_ n: Int) {
    let keys = photos[all[n].id] ?? []
    let mine = (0..<whole.count).filter { keys.contains(whole.key($0).low) }
    all[n].photos = mine.count
    all[n].cover = mine.first { i in Fixtures.photos[account.source(whole.key(i))].ratio > 1 }.map { whole.key($0) } ?? mine.first.map { whole.key($0) }
    all[n].coverColor = all[n].cover.map { Fixtures.colors[account.source($0)] } ?? 0
    for i in (linked[all[n].id] ?? []).indices {
      let keys = albumKeys[linked[all[n].id]![i].id] ?? []
      let rows = (0..<whole.count).filter { keys.contains(whole.key($0).low) }
      linked[all[n].id]?[i].photos = rows.count
      linked[all[n].id]?[i].cover = rows.first.map { whole.key($0) }
      linked[all[n].id]?[i].coverColor = rows.first.map { Fixtures.colors[account.source(whole.key($0))] } ?? 0
    }
    all[n].albums = linked[all[n].id]?.count ?? 0
  }

  func spaces() -> AsyncStream<SpacesState> {
    if state == "failed" { return AsyncStream { $0.yield(.failed) } }
    return follow { [self] in .ready(lock.withLock { all }) }
  }

  func space(_ id: RemoteId) -> AsyncStream<Space?> { follow { [self] in lock.withLock { all.first { $0.id == id } } } }
  func albums(of space: RemoteId) -> AsyncStream<[SpaceAlbumCard]> {
    follow { [self] in
      lock.withLock {
        (linked[space] ?? []).sorted { $0.linkedAt > $1.linkedAt }.map {
          SpaceAlbumCard(id: $0.id, name: $0.name, cover: $0.cover, coverColor: $0.coverColor, photos: $0.photos, showsInSpace: $0.showsInSpace, linkedAt: $0.linkedAt)
        }
      }
    }
  }
  /// The spaces that hold a photo, by its row, with their colours: what the server's `POST /assets/spaces` says (B15).
  func spaces(holding rows: [Int64]) -> [Int64: [RemoteId]] {
    lock.withLock {
      var found: [Int64: [RemoteId]] = [:]
      for space in all { for row in rows where photos[space.id]?.contains(row) == true { found[row, default: []].append(space.id) } }
      return found
    }
  }

  var colors: [RemoteId: SpaceColor] { lock.withLock { Dictionary(uniqueKeysWithValues: all.compactMap { s in s.color.map { (s.id, $0) } }) } }

  func rows(of space: RemoteId) async throws -> Set<RowKey> { lock.withLock { Set((photos[space] ?? []).map { RowKey(low: $0) }) } }
  func users() async throws -> [AlbumUser] { Array(people.dropFirst()) }

  func refs(_ rows: [RowKey]) async throws -> [AssetRef] {
    rows.compactMap { row in
      let onServer = whole.keysLow.firstIndex(of: row.low).map { whole.tile($0).contains(.onServer) } ?? false
      return AssetRef(row: row, remote: onServer ? RemoteId(high: 1, low: UInt64(row.low)) : nil, device: onServer ? nil : DeviceKey("\(row.low)"))
    }
  }

  func refresh(_: RemoteId?) async -> AppError? {
    try? await Task.sleep(for: .milliseconds(400))
    return state == "offline" ? .offline : nil
  }

  // MARK: Changing

  private func answer() async -> AppError? {
    try? await Task.sleep(for: .milliseconds(600))
    return refuses ? .forbidden : state == "offline" ? .offline : nil
  }

  func start(_ change: SpaceChange) -> Task<SpaceResult, Never> {
    Task.detached { [self] in
      if case .viewed = change {} else if let error = await answer() { return SpaceResult(error: error) }
      var created: RemoteId?, done: [RemoteId] = []
      self.change {
        func edit(_ id: RemoteId, _ body: (inout Space) -> Void) { if let n = all.firstIndex(where: { $0.id == id }) { body(&all[n]) } }
        switch change {
        case let .create(name, description, color):
          let id = Self.id(500 + all.count)
          created = id
          var space = Space(id: id, name: name.trimmingCharacters(in: .whitespaces), createdBy: Self.me, createdAt: 1_790_000_000_000)
          space.description = description
          space.role = .owner
          space.color = color ?? .primary
          space.members = [SpaceMember(people[0], .owner)]
          space.management = MemberManagement(canAddMembers: true, canChangeRoles: true)
          all.append(space)
        case let .edit(id, new):
          edit(id) {
            if let name = new.name { $0.name = name }
            if let text = new.description { $0.description = text }
            if let color = new.color { $0.color = color }
          }
        case let .delete(id), let .leave(id): all.removeAll { $0.id == id }
        case let .showInTimeline(id, show): edit(id) { $0.showsInTimeline = show }
        case let .prefer(id, preference, on): edit(id) { $0.preferences[preference] = on }
        case let .viewed(id): edit(id) { $0.newPhotos = 0 }
        case let .addMembers(id, users):
          done = users
          edit(id) { space in space.members += people.filter { users.contains($0.id) }.map { SpaceMember($0, .viewer) } }
        case let .removeMember(id, user): edit(id) { $0.members.removeAll { $0.id == user } }
        case let .setRole(id, user, role): edit(id) { space in if let n = space.members.firstIndex(where: { $0.id == user }) { space.members[n].role = role } }
        case let .permit(id, permission, allowed):
          edit(id) { space in
            if permission == .editorsAddMembers { space.management?.editorsCanAddMembers = allowed } else { space.management?.editorsCanChangeRoles = allowed }
          }
        }
      }
      return SpaceResult(created: created, done: done)
    }
  }

  func add(_ refs: [AssetRef], to space: RemoteId) -> Task<AddResult, Never> {
    Task.detached { [self] in
      if let error = await answer() {
        return AddResult(failed: Dictionary(refs.compactMap(\.remote).map { ($0, error) }) { a, _ in a }, left: refs, error: error)
      }
      let remote = refs.compactMap(\.remote), device = refs.filter { $0.remote == nil }.compactMap(\.device)
      self.change {
        photos[space, default: []].formUnion(remote.map { Int64($0.low) })
        if let n = all.firstIndex(where: { $0.id == space }) { count(n) }
      }
      let taken = await request(device, into: .space(space))
      return AddResult(added: remote, uploading: device.filter { taken.contains($0) })
    }
  }

  func remove(_ assets: [RemoteId], from space: RemoteId) -> Task<SpaceRemoval, Never> {
    Task.detached { [self] in
      if let error = await answer() { return SpaceRemoval(error: error) }
      // Every fifth stays: it is in an album of the space.
      let kept = assets.filter { $0.low % 5 == 0 }, removed = assets.filter { $0.low % 5 != 0 }
      self.change {
        photos[space, default: []].subtract(removed.map { Int64($0.low) })
        if let n = all.firstIndex(where: { $0.id == space }) { count(n) }
      }
      return SpaceRemoval(removed: removed, kept: kept.count, albums: kept.isEmpty ? [] : ["Summer"])
    }
  }

  // MARK: Albums of spaces

  func albums(of space: RemoteId) -> AsyncStream<SpaceAlbumsState> {
    follow { [self] in .ready(lock.withLock { SpaceAlbumsContent(albums: linked[space] ?? [], folders: folders[space] ?? []) }) }
  }

  func linkable(into _: RemoteId) async throws -> [Album] { lock.withLock { own } }
  func rows(inAlbum album: RemoteId) async throws -> Set<RowKey> { lock.withLock { Set((albumKeys[album] ?? []).map { RowKey(low: $0) }) } }

  func start(_ change: SpaceAlbumChange) -> Task<SpaceAlbumResult, Never> {
    Task.detached { [self] in
      if let error = await answer() { return SpaceAlbumResult(error: error) }
      var result = SpaceAlbumResult()
      self.change {
        let space = change.space
        func album(_ id: RemoteId, _ body: (inout SpaceAlbum) -> Void) {
          if let i = linked[space]?.firstIndex(where: { $0.id == id }) { body(&linked[space]![i]) }
        }
        func folder(_ id: RemoteId, _ body: (inout SpaceAlbumFolder) -> Void) {
          if let i = folders[space]?.firstIndex(where: { $0.id == id }) { body(&folders[space]![i]) }
        }
        switch change {
        case let .link(_, ids, at):
          for id in ids {
            guard let made = own.first(where: { $0.id == id }) else { continue }
            var album = SpaceAlbum(id: id, name: made.name)
            album.folder = at
            album.linkedAt = 1_800_000_000_000 + Int64(linked[space]?.count ?? 0)
            album.role = made.role
            linked[space, default: []].append(album)
            own.removeAll { $0.id == id }
            result.linked.append(id)
          }
        case let .createAlbum(_, name, at):
          let id = Self.id(1000 + (linked[space]?.count ?? 0))
          var album = SpaceAlbum(id: id, name: name)
          album.folder = at
          album.role = .owner
          album.linkedAt = 1_800_000_000_000
          linked[space, default: []].append(album)
          result.created = id
          result.wasMade = true
        case let .unlink(_, id): linked[space]?.removeAll { $0.id == id }
        case let .showInSpace(_, id, show): album(id) { $0.showsInSpace = show }
        case let .showInMyTimeline(_, id, show): album(id) { $0.isHiddenFromMyTimeline = !show }
        case let .createFolder(_, name, parent):
          if folders[space, default: []].contains(where: { $0.parent == parent && $0.name.lowercased() == name.lowercased() }) {
            result.error = .validation("A folder with that name already exists here")
            return
          }
          let id = Self.id(1500 + (folders[space]?.count ?? 0))
          folders[space, default: []].append(SpaceAlbumFolder(id: id, name: name, parent: parent))
          result.created = id
        case let .renameFolder(_, id, name): folder(id) { $0.name = name }
        case let .moveFolder(_, id, parent): folder(id) { $0.parent = parent }
        case let .deleteFolder(_, id):
          let parent = folders[space]?.first { $0.id == id }?.parent
          for i in (folders[space] ?? []).indices where folders[space]![i].parent == id { folders[space]![i].parent = parent }
          for i in (linked[space] ?? []).indices where linked[space]![i].folder == id { linked[space]![i].folder = parent }
          folders[space]?.removeAll { $0.id == id }
        case let .moveAlbum(_, id, at): album(id) { $0.folder = at }
        }
        if let n = all.firstIndex(where: { $0.id == space }) { count(n) }
      }
      return result
    }
  }

  func add(_ refs: [AssetRef], to album: RemoteId, in space: RemoteId) -> Task<AddResult, Never> {
    Task.detached { [self] in
      if let error = await answer() { return AddResult(left: refs, error: error) }
      let remote = refs.compactMap(\.remote)
      self.change {
        albumKeys[album, default: []].formUnion(remote.map { Int64($0.low) })
        if let n = all.firstIndex(where: { $0.id == space }) { count(n) }
      }
      return AddResult(added: remote)
    }
  }

  func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never> {
    Task.detached { [self] in
      if let error = await answer() { return RemoveResult(error: error) }
      self.change {
        albumKeys[album, default: []].subtract(assets.map { Int64($0.low) })
        for n in all.indices { count(n) }
      }
      return RemoveResult(removed: assets)
    }
  }

  // MARK: Uploads

  func request(_ files: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> {
    if files.isEmpty { return [] }
    change { waiting += files.map { PendingUpload($0, name: "IMG_\($0.localIdentifier).HEIC") } }
    Task.detached { [self] in
      try? await Task.sleep(for: .seconds(6))
      self.change { waiting.removeAll() }
    }
    return Set(files)
  }

  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { follow { [self] in lock.withLock { waiting } } }
  func cancel(into _: CollectionTarget) async { change { waiting.removeAll { !$0.isFailed } } }
  func clearFailed(into _: CollectionTarget) async { change { waiting.removeAll(where: \.isFailed) } }

  // MARK: Timelines

  func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope, self) }

  /// Every third photo of the server is somebody else's, so that the pickers have something to refuse.
  func facts(_ rows: [RowKey]) async throws -> [RowKey: PhotoFacts] {
    let refs = try await self.refs(rows)
    return Dictionary(refs.map { ref in
      (ref.row, PhotoFacts(ref: ref, owner: ref.remote == nil ? nil : ref.row.low % 3 == 0 ? people[1].id : Self.me))
    }) { a, _ in a }
  }

  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of asset: RemoteId) async throws -> RowKey? { RowKey(low: Int64(asset.low)) }

  fileprivate func states(_ scope: TimelineScope) -> AsyncStream<TimelineState> {
    let version = Counter()
    return follow { [self] in
      let keys: Set<Int64>
      switch scope {
      case let .space(id):
        if state == "first" { return .ready(IndexSnapshot(version: version.next(), keysLow: [], days: [], colors: [], flags: [])) }
        keys = lock.withLock { photos[id] ?? [] }
      case let .spaceAlbum(_, album): keys = lock.withLock { albumKeys[album] ?? [] }
      default: return .ready(whole)
      }
      let rows = (0..<whole.count).filter { keys.contains(whole.key($0).low) }
      return .ready(IndexSnapshot(
        version: version.next(), keysLow: rows.map { whole.keysLow[$0] }, days: rows.map { whole.days[$0] }, colors: rows.map { whole.colors[$0] },
        flags: rows.map { whole.flags[$0] }, shapes: whole.shapes.map { s in rows.map { s[$0] } }
      ))
    }
  }

  private final class Counter: @unchecked Sendable {
    private var n: Int64 = 0
    func next() -> Int64 {
      n += 1
      return n
    }
  }

  private final class Source: TimelineSource {
    let scope: TimelineScope
    private let library: BenchSpaceLibrary
    init(_ scope: TimelineScope, _ library: BenchSpaceLibrary) {
      self.scope = scope
      self.library = library
    }

    /// `-albumLoad 3`: a space's photos too take that many seconds to come, to see its page while they load.
    func states() -> AsyncStream<TimelineState> {
      let delay = UserDefaults.standard.double(forKey: "albumLoad")
      guard delay > 0, case .space = scope else { return library.states(scope) }
      let library = library, scope = scope
      return AsyncStream(bufferingPolicy: .bufferingNewest(1)) { put in
        put.yield(.loading)
        let task = Task {
          try? await Task.sleep(for: .seconds(delay))
          for await state in library.states(scope) {
            if Task.isCancelled { break }
            put.yield(state)
          }
          put.finish()
        }
        put.onTermination = { _ in task.cancel() }
      }
    }
    func refresh() {}
  }
}
