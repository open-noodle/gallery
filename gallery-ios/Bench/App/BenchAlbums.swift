import CoreAPI
import CoreModel
import FeatureAlbums
import Foundation
import GalleryImages
import GalleryStrings
import SwiftUI
import UITimeline

/// Settings a bench run keeps in memory only. Kept between launches, a sort chosen by one UI test reached the next test,
/// and choosing the same sort again reverses it, so the Albums tests failed on every second run.
final class BenchMemoryStore: SettingsStore, @unchecked Sendable {
  private var text: String?

  /// `-rememberPlaces YES`: albums and spaces open where they were left, as the setting says.
  init() {
    guard UserDefaults.standard.bool(forKey: "rememberPlaces") else { return }
    var settings = AppSettings()
    settings.rememberPlaces = true
    text = (try? JSONEncoder().encode(settings)).map { String(decoding: $0, as: UTF8.self) }
  }

  func read() -> String? { text }
  func write(_ text: String) { self.text = text }
}

/// Albums over the bundled library, as a server of one's own would have them: `-albumsState empty|offline|arriving|failed|many`
/// shows the other states, `-refuse 1` a server that says no, `-role viewer|editor` whose they are, `-pinned NAME` an album that
/// is pinned, `-featureLevel 3` a server without pinning.
@MainActor final class BenchAlbums {
  let feature: AlbumsFeature
  let library: BenchAlbumLibrary

  init(_ t: Timeline) {
    let library = BenchAlbumLibrary(t.account, t.index.snapshot)
    self.library = library
    let offline = library.state == "offline"
    let level = UserDefaults.standard.object(forKey: "featureLevel") == nil ? 5 : UserDefaults.standard.integer(forKey: "featureLevel")
    let capabilities: Set<Capability> = level >= 4 ? [.albumEditors, .spaceAlbums, .albumPinning] : [.albumEditors, .spaceAlbums]
    let ports = AlbumsPorts(
      albums: library, timelines: library, uploads: library, settings: AppSettingsPort(BenchMemoryStore()),
      status: {
        AsyncStream { put in
          put.yield(AlbumsStatus(
            AlbumContext(Capabilities(capabilities, loaded: true), isOnline: !offline), hasSynced: library.state != "arriving"
          ))
        }
      },
      refresh: { try? await Task.sleep(for: .seconds(1)) }
    )
    feature = AlbumsFeature(ports, BenchPictures(t), strings: t.model.strings)
    feature.hooks.shareLink = { _ in }
    feature.hooks.linkToSpace = { _ in }
    feature.hooks.slideshow = { _ in }
    feature.hooks.activity = { _ in }
  }
}

private final class BenchPictures: GridPicturing {
  let thumbs: Thumbs
  private let details: FixtureDetails
  var tileDetails: (any TimelineDetails)? { details }

  init(_ t: Timeline) {
    thumbs = t.model.thumbs
    details = t.details
  }

  func listen(_: AnyObject, _: @escaping () -> Void) {}
}

/// Everything the ports need, in memory, after a moment.
final class BenchAlbumLibrary: AlbumsPort, TimelinePort, CollectionUploads, @unchecked Sendable {
  let state = UserDefaults.standard.string(forKey: "albumsState") ?? ""
  private let refuses = UserDefaults.standard.bool(forKey: "refuse")
  private let role = AlbumRole(rawValue: UserDefaults.standard.string(forKey: "role") ?? "") ?? .owner
  private let account: Account
  private let whole: IndexSnapshot
  private let lock = NSLock()
  private var all: [AlbumDetails] = []
  private var photos: [RemoteId: Set<Int64>] = [:]
  private var waiting: [PendingUpload] = []
  private var listeners: [Int: @Sendable () -> Void] = [:]
  private var next = 0
  let hasTimelineSpace = LiveValue<Bool?>.fixed(false)

  private static func id(_ n: Int) -> RemoteId { RemoteId(high: 0x4000, low: UInt64(n)) }
  private let people = [
    AlbumUser(id: id(900), name: "Maria", email: "maria@example.com", color: "blue"), AlbumUser(id: id(901), name: "Anna", email: "anna@example.com", color: "pink"),
    AlbumUser(id: id(902), name: "Ben", email: "ben@example.com", color: "green"), AlbumUser(id: id(903), name: "Zoe", email: "zoe@example.com", color: "amber"),
    AlbumUser(id: id(904), name: "Yusuf", email: "yusuf@example.com", color: "purple"), AlbumUser(id: id(905), name: "Mia", email: "mia@example.com", color: "red"),
  ]

  init(_ account: Account, _ snapshot: IndexSnapshot) {
    self.account = account
    whole = snapshot
    guard state != "empty", state != "arriving" else { return }
    let names = ["Dolomites", "Summer in Portugal", "Family", "Lisbon", "Garden", "The very long name of an album that goes on and on", "Empty"]
    let total = state == "many" ? 400 : names.count
    for n in 0..<total {
      var keys = Set<Int64>()
      if n != 6 { for i in 0..<snapshot.count where Fixtures.photos[account.source(snapshot.key(i))].cluster == n % max(1, Fixtures.clusters) { keys.insert(snapshot.key(i).low) } }
      photos[Self.id(n)] = keys
      var album = Album(id: Self.id(n), name: n < names.count ? names[n] : "Album \(n)", createdAt: 1_700_000_000_000 + Int64(n) * 86_400_000, updatedAt: Int64(n))
      album.description = n == 0 ? "Three days from hut to hut, with too much luggage." : n == 1 ? "Surf, sardines and sunburn" : ""
      album.role = n == 2 ? .editor : role
      let others = n % 3 == 0 ? Array(people[1...(1 + n % 5)]) : []
      album.owner = album.role == .owner ? people[0] : people[1]
      let owner = AlbumMember(album.owner!, .owner)
      let members = [owner] + (album.role == .owner ? others : [people[0]] + others.filter { $0.id != people[1].id }).map { AlbumMember($0, .editor) }
      album.isShared = members.count > 1
      album.isPinned = album.name == UserDefaults.standard.string(forKey: "pinned")
      all.append(AlbumDetails(album, members: members))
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
      put.onTermination = { [weak self] _ in
        Task.detached { self?.forget(id) }
      }
      put.yield(read())
    }
  }

  private func forget(_ id: Int) { _ = lock.withLock { listeners.removeValue(forKey: id) } }

  private func count(_ n: Int) {
    let keys = photos[all[n].album.id] ?? []
    let mine = (0..<whole.count).filter { keys.contains(whole.key($0).low) }
    all[n].album.photos = mine.count
    all[n].album.cover = mine.first { i in Fixtures.photos[account.source(whole.key(i))].ratio > 1 }.map { whole.key($0) } ?? mine.first.map { whole.key($0) }
    all[n].album.coverColor = all[n].album.cover.map { Fixtures.colors[account.source($0)] } ?? 0
    all[n].album.lastAt = mine.first.map { Int64(whole.days[$0]) * 86_400_000 }
    all[n].album.firstAt = mine.last.map { Int64(whole.days[$0]) * 86_400_000 }
  }

  func albums() -> AsyncStream<AlbumsState> {
    if state == "failed" { return AsyncStream { $0.yield(.failed) } }
    return follow { [self] in .ready(lock.withLock { all.map(\.album) }) }
  }

  func album(_ id: RemoteId) -> AsyncStream<AlbumDetails?> { follow { [self] in lock.withLock { all.first { $0.album.id == id } } } }
  func rows(of album: RemoteId) async throws -> Set<RowKey> { lock.withLock { Set((photos[album] ?? []).map { RowKey(low: $0) }) } }
  func albums(with _: RemoteId) async throws -> [Album] { [] }
  func users() async throws -> [AlbumUser] { Array(people.dropFirst()) }

  func refs(_ rows: [RowKey]) async throws -> [AssetRef] {
    rows.compactMap { row in
      let onServer = whole.keysLow.firstIndex(of: row.low).map { whole.tile($0).contains(.onServer) } ?? false
      return AssetRef(row: row, remote: onServer ? RemoteId(high: 1, low: UInt64(row.low)) : nil, device: onServer ? nil : DeviceKey("\(row.low)"))
    }
  }

  func spaceLinks(of album: RemoteId) async throws -> [AlbumSpaceLink] {
    album == Self.id(0)
      ? [AlbumSpaceLink(space: Self.id(950), name: "Alps", showsInTimeline: true), AlbumSpaceLink(space: Self.id(951), name: "Family", showsInTimeline: false)] : []
  }

  // MARK: Changing

  private func answer() async -> AppError? {
    try? await Task.sleep(for: .milliseconds(600))
    return refuses ? .validation("No") : state == "offline" ? .offline : nil
  }

  func start(_ change: AlbumChange) -> Task<AlbumResult, Never> {
    Task.detached { [self] in
      if let error = await answer() { return AlbumResult(error: error) }
      var created: RemoteId?
      self.change {
        func edit(_ id: RemoteId, _ body: (inout AlbumDetails) -> Void) { if let n = all.firstIndex(where: { $0.album.id == id }) { body(&all[n]) } }
        switch change {
        case let .create(name, description, assets, device):
          let id = Self.id(500 + all.count)
          created = id
          var album = Album(id: id, name: name, createdAt: 1_790_000_000_000, updatedAt: 1_790_000_000_000)
          album.description = description
          album.role = .owner
          album.owner = people[0]
          all.append(AlbumDetails(album, members: [AlbumMember(people[0], .owner)]))
          photos[id] = Set(assets.map { Int64($0.low) })
          count(all.count - 1)
          _ = device
        case let .edit(id, new):
          edit(id) {
            if let name = new.name { $0.album.name = name }
            if let text = new.description { $0.album.description = text }
            if let date = new.createdAt { $0.album.createdAt = date }
            if let order = new.order { $0.album.order = order }
            if let on = new.isActivityEnabled { $0.album.isActivityEnabled = on }
            if let cover = new.cover { $0.album.cover = RowKey(low: Int64(cover.low)) }
            if let pinned = new.isPinned { $0.album.isPinned = pinned }
          }
        case let .delete(id), let .leave(id): all.removeAll { $0.album.id == id }
        case let .addUsers(id, users):
          edit(id) { details in
            details.members += people.filter { users.contains($0.id) }.map { AlbumMember($0, .editor) }
            details.album.isShared = true
          }
        case let .removeUser(id, user): edit(id) { $0.members.removeAll { $0.id == user } }
        case .unlink: break
        }
      }
      return AlbumResult(created: created)
    }
  }

  func add(_ refs: [AssetRef], to album: RemoteId) -> Task<AddResult, Never> {
    Task.detached { [self] in
      if let error = await answer() {
        return AddResult(failed: Dictionary(refs.compactMap(\.remote).map { ($0, error) }) { a, _ in a }, left: refs, error: error)
      }
      let remote = refs.compactMap(\.remote), device = refs.filter { $0.remote == nil }.compactMap(\.device)
      let known = lock.withLock { photos[album] ?? [] }
      self.change {
        photos[album, default: []].formUnion(remote.map { Int64($0.low) })
        if let n = all.firstIndex(where: { $0.album.id == album }) { count(n) }
      }
      let taken = await request(device, into: .album(album))
      return AddResult(
        added: remote.filter { !known.contains(Int64($0.low)) }, already: remote.filter { known.contains(Int64($0.low)) }, uploading: device.filter { taken.contains($0) })
    }
  }

  func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never> {
    Task.detached { [self] in
      if let error = await answer() { return RemoveResult(failed: Dictionary(assets.map { ($0, error) }) { a, _ in a }, error: error) }
      self.change {
        photos[album, default: []].subtract(assets.map { Int64($0.low) })
        if let n = all.firstIndex(where: { $0.album.id == album }) { count(n) }
      }
      return RemoveResult(removed: assets)
    }
  }

  // MARK: Uploads

  func request(_ files: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> {
    if files.isEmpty { return [] }
    change { waiting += files.enumerated().map { PendingUpload($1, name: "IMG_\($1.localIdentifier).HEIC", isFailed: $0 == 1, reason: $0 == 1 ? "File too large" : nil) } }
    Task.detached { [self] in
      for step in 1...40 {
        try? await Task.sleep(for: .milliseconds(250))
        self.change { for i in waiting.indices where !waiting[i].isFailed { waiting[i].fraction = Double(step) / 40 } }
      }
      self.change { waiting.removeAll { !$0.isFailed } }
    }
    return Set(files)
  }

  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { follow { [self] in lock.withLock { waiting } } }
  func cancel(into _: CollectionTarget) async { change { waiting.removeAll { !$0.isFailed } } }
  func clearFailed(into _: CollectionTarget) async { change { waiting.removeAll(where: \.isFailed) } }

  // MARK: Timelines

  func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope, self) }
  func facts(_: [RowKey]) async throws -> [RowKey: PhotoFacts] { [:] }
  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of asset: RemoteId) async throws -> RowKey? { RowKey(low: Int64(asset.low)) }

  fileprivate func states(_ scope: TimelineScope) -> AsyncStream<TimelineState> {
    let version = Counter()
    return follow { [self] in
      guard case let .album(id) = scope else { return .ready(whole) }
      let (keys, isOldestFirst) = lock.withLock { (photos[id] ?? [], all.first { $0.album.id == id }?.album.order == .oldestFirst) }
      var rows = (0..<whole.count).filter { keys.contains(whole.key($0).low) }
      if isOldestFirst { rows.reverse() }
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
    private let library: BenchAlbumLibrary
    init(_ scope: TimelineScope, _ library: BenchAlbumLibrary) {
      self.scope = scope
      self.library = library
    }

    /// `-albumLoad 3`: an album's photos take that many seconds to come, to see its page while they load.
    func states() -> AsyncStream<TimelineState> {
      let delay = UserDefaults.standard.double(forKey: "albumLoad")
      guard delay > 0, case .album = scope else { return library.states(scope) }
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
