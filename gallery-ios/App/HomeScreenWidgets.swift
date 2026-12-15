import CoreAPI
import CoreDB
import CoreGraphics
import CoreHTTP
import CoreModel
import CoreREST
import FeatureMemories
import Foundation
import GalleryImages
import GalleryStrings
import HomeWidgets
import Synchronization
import WidgetKit

/// The home-screen widgets' shelf: the app fetches, decodes and scales what they show, and writes it to the app group, since
/// the extension has no token. Written per session, gone at its end, and swept whenever a photo on it changes.
final class HomeScreenWidgets: Sendable {
  private struct State {
    var running = false
    var again = false
    /// When photos were last written; nil while there were none to write.
    var preparedAt: Int64?
    var triedAt: Int64?
    /// When the server was last asked about the shelf's photos.
    var checkedAt: Int64?
    /// The day (days since 1970, here) today's memories were last fetched: the first background run of another day fetches again.
    var laneDay: Int?
    /// Every kind reloads at the next write: the words a widget says changed, which are not on the shelf.
    var reloadAll = false
    var strings: Strings
  }

  private let keeper: ShelfKeeper
  private let photos: DatabaseWidgetPhotos
  private let sessions: SessionManager
  private let memories: any Memories
  private let loader: ImageLoader
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let log: FileLog
  private let state: Mutex<State>
  /// New photos at most this often while the library changes; a refresh run brings new ones anyway.
  static let fresh: Int64 = 30 * 60_000
  /// The server is asked about the shelf's photos at every run, but not more often than this while a sync writes.
  static let checkEvery: Int64 = 60_000

  static func folder() -> ShelfFolder? { ShelfFolder.appGroup(AppBase.info("AppGroup")) }

  init(
    _ keeper: ShelfKeeper, _ db: CoreDatabase, _ sessions: SessionManager, _ memories: any Memories, _ loader: ImageLoader,
    transport: @escaping @Sendable (Session) -> any HTTPTransport, strings: Strings, log: FileLog
  ) {
    self.keeper = keeper
    photos = DatabaseWidgetPhotos(db)
    self.sessions = sessions
    self.memories = memories
    self.loader = loader
    self.transport = transport
    self.log = log
    state = Mutex(State(strings: strings))
  }

  private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

  func start(foreground: LiveValue<Bool>) {
    Task { [self] in
      for await session in sessions.state.values() {
        if case .active = session {
          await refresh()
        } else {
          // The end hook has cleared it; this covers a start after the app was ended halfway through one.
          state.withLock { state in
            state.preparedAt = nil
            state.triedAt = nil
            state.checkedAt = nil
          }
          do { try await keeper.clear() } catch { log.error("widgets", "clear", error) }
          WidgetCenter.shared.reloadAllTimelines()
        }
      }
    }
    Task { [self] in
      for await _ in photos.changes() {
        // A sync writes in bursts.
        try? await Task.sleep(for: .seconds(2))
        await sweep()
        // Without photos yet, the last change of a first sync must not be lost to the wait between tries.
        let wait = state.withLock { state in
          state.preparedAt == nil ? state.triedAt.map { max(0, 15_000 - (now - $0)) } : nil
        }
        if let wait, wait > 0 { try? await Task.sleep(for: .milliseconds(wait)) }
        if isStale { await refresh() } else { await check(force: false) }
      }
    }
    Task { [self] in
      var shown: [RemoteId]?
      for await lane in memories.lane.values() {
        let now = lane.map { $0.flatMap { $0.photos.compactMap(\.id) } }
        if lane != nil { state.withLock { $0.laneDay = ShelfMemories.day(Date(), in: .autoupdatingCurrent) } }
        guard now != nil, now != shown else { continue }
        shown = now
        await refresh()
      }
    }
    Task { [self] in
      for await up in foreground.values() where up {
        if await isDue() { await refresh() } else { await check(force: true) }
      }
    }
  }

  /// The language changed: captions are said again.
  func speak(_ strings: Strings) {
    state.withLock { state in
      state.strings = strings
      state.reloadAll = true
    }
    Task { await refresh() }
  }

  /// In the system's refresh and processing runs: new photos, if the last are not new; the server asked about those there are.
  func refreshInBackground() async {
    // The first run after local midnight fetches today's memories again (`specs/2026-12-15-native-widgets-design.md`,
    // "2. On this day"); the lane's change writes the shelf.
    let laneDay = state.withLock { $0.laneDay }
    if ShelfMemories.isStale(fetchedOn: laneDay, now: Date(), in: .autoupdatingCurrent), await isOnThisDayPlaced() {
      await fetchLane()
    }
    if await isDue() { await refresh() } else { await check(force: true) }
  }

  /// Only a placed On this day widget needs the lane in the background.
  private func isOnThisDayPlaced() async -> Bool {
    let kinds = (try? await WidgetCenter.shared.currentConfigurations().map(\.kind)) ?? []
    return kinds.contains(WidgetKinds.memories)
  }

  /// Asks for today's lane and waits for it, 20 seconds at most: a background run is short.
  private func fetchLane() async {
    let before = memories.lane.value
    memories.refresh()
    await withTaskGroup(of: Void.self) { group in
      group.addTask { [memories] in
        for await lane in memories.lane.values() where lane != nil && lane != before { return }
      }
      group.addTask { try? await Task.sleep(for: .seconds(20)) }
      await group.next()
      group.cancelAll()
    }
    state.withLock { $0.laneDay = ShelfMemories.day(Date(), in: .autoupdatingCurrent) }
  }

  /// Its photos are older than `fresh`; without any, 15 seconds after the last try, since a first sync writes all the time.
  private var isStale: Bool {
    let now = now
    return state.withLock { state in
      if let at = state.preparedAt { return now - at >= Self.fresh }
      return state.triedAt.map { now - $0 >= 15_000 } ?? true
    }
  }

  /// Its photos are old, or a widget was set to an album whose photos are not there yet.
  private func isDue() async -> Bool {
    if isStale { return true }
    return await keeper.isWaiting()
  }

  /// Takes off what may no longer be shown, at once: a photo that was just locked does not wait for new ones.
  private func sweep() async {
    guard case let .active(session) = sessions.state.value else { return }
    let library = ShelfSource(session, photos, memories, loader, state.withLock { $0.strings })
    let before = keeper.folder.shelf()
    do {
      _ = try await sessions.run(session, work: { try await self.keeper.sweep(library) }) { changed in
        if changed { self.reload(after: before) }
      }
    } catch {
      log.error("widgets", "sweep", error)
    }
  }

  /// Asks the server about every photo on the shelf and takes off those it no longer shows: the widget cannot ask it
  /// (`specs/2026-12-15-native-widgets-design.md`, "What may be shown"). Unless `force`, not twice within `checkEvery`.
  private func check(force: Bool) async {
    guard case let .active(session) = sessions.state.value else { return }
    let now = now
    let isDue = state.withLock { state in
      guard force || state.checkedAt.map({ now - $0 >= Self.checkEvery }) ?? true else { return false }
      state.checkedAt = now
      return true
    }
    guard isDue else { return }
    let server = ShelfServerCheck(ServerAssetCalls(ApiCaller(transport(session))))
    let before = keeper.folder.shelf()
    do {
      _ = try await sessions.run(session, work: { try await self.keeper.check(server) }) { changed in
        if changed { self.reload(after: before) }
      }
    } catch {
      log.error("widgets", "check", error)
    }
  }

  /// Only the kinds whose content changed (`WidgetKinds`): a widget has a daily budget of reloads.
  private func reload(after before: Shelf?) {
    let all = state.withLock { state in
      defer { state.reloadAll = false }
      return state.reloadAll
    }
    if all { return WidgetCenter.shared.reloadAllTimelines() }
    for kind in WidgetKinds.changed(before, keeper.folder.shelf()) { WidgetCenter.shared.reloadTimelines(ofKind: kind) }
  }

  /// One at a time; asked again meanwhile, it runs once more after.
  func refresh() async {
    let isFirst = state.withLock { state in
      if state.running { state.again = true }
      defer { state.running = true }
      return !state.running
    }
    guard isFirst else { return }
    repeat {
      if case let .active(session) = sessions.state.value { await prepare(session) }
    } while state.withLock { state in
      defer { state.again = false }
      state.running = state.again
      return state.again
    }
  }

  private func prepare(_ session: Session) async {
    let now = now
    let strings = state.withLock { state in
      state.triedAt = now
      return state.strings
    }
    let library = ShelfSource(session, photos, memories, loader, strings)
    let before = keeper.folder.shelf()
    do {
      let outcome = try await sessions.run(session, work: { try await self.keeper.prepare(library) }) { prepared in
        try await self.keeper.commit(prepared, language: strings.locale.tag)
        // Right after a sign-in the database is still empty: the next change brings photos at once, not in half an hour.
        let isEmpty = prepared.shelf[.all]?.photos.isEmpty ?? true
        self.state.withLock { $0.preparedAt = isEmpty ? nil : now }
      }
      if outcome == .committed {
        reload(after: before)
        // New photos are asked about at once: the database may not know yet what another device did.
        await check(force: true)
      }
    } catch {
      log.error("widgets", "prepare", error)
    }
  }
}

/// The server's word on a widget's photo, for the shelf.
private struct ShelfServerCheck: ShelfServer {
  let calls: ServerAssetCalls
  init(_ calls: ServerAssetCalls) { self.calls = calls }

  func verdict(_ photo: RemoteId) async -> ShelfVerdict {
    switch await calls.mayShowOnWidget(photo) {
    case true?: .shows
    case false?: .gone
    case nil: .unknown
    }
  }
}

/// What the shelf is made of, for one session: the database, today's memories and the pictures the app shows.
private final class ShelfSource: ShelfLibrary {
  private let session: Session
  private let photos: DatabaseWidgetPhotos
  private let memories: any Memories
  private let loader: ImageLoader
  private let words: MemoryWords
  private let strings: Strings
  private let facts = Mutex<[RemoteId: PhotoFacts]>([:])

  init(_ session: Session, _ photos: DatabaseWidgetPhotos, _ memories: any Memories, _ loader: ImageLoader, _ strings: Strings) {
    self.session = session
    self.photos = photos
    self.memories = memories
    self.loader = loader
    words = MemoryWords(strings)
    self.strings = strings
  }

  func albums() async throws -> [ShelfAlbum] { try await photos.albums().map { ShelfAlbum(id: $0.id, name: $0.name) } }

  /// Albums, then the Spaces the viewer is in (none on a stock Immich server), then people: the viewer's own named ones, and
  /// somebody of a Space from the people of Spaces synced here. A server that does not sync them (an older Gallery) lists only
  /// the viewer's own.
  // TODO(widgets B2): a bounded fetch of a Space person's photo list in the background run where the local people of Spaces
  // are incomplete (`specs/2026-12-15-native-widgets-design.md`, "Who writes, and when"); until then only the local path.
  func collections() async throws -> [ShelfCollection] {
    let viewer = session.account.userId
    let albums = try await albums().map(ShelfCollection.init(album:))
    let spaces = try await photos.spaces(of: viewer).map {
      ShelfCollection(identity: WidgetSource.space($0.id).identity, name: $0.name, family: .space)
    }
    let own = try await photos.people(of: viewer).map {
      ShelfCollection(identity: WidgetSource.person($0.id).identity, name: $0.name, family: .person)
    }
    let ofSpaces = try await photos.spacePeople(of: viewer).compactMap { one -> ShelfCollection? in
      guard let space = one.space else { return nil }
      return ShelfCollection(
        identity: WidgetSource.spacePerson(space: space, person: one.id).identity, name: one.name, family: .person, section: one.spaceName
      )
    }
    return albums + spaces + own + ofSpaces
  }

  /// A Space's name and colour, for its badge.
  func facts(_ key: ShelfKey) async throws -> ShelfFacts? {
    guard case let .space(id) = key, let space = try await photos.spaces(of: session.account.userId).first(where: { $0.id == id }) else {
      return nil
    }
    return ShelfFacts(name: space.name, color: space.color)
  }

  /// As the app names an account elsewhere: a widget set up under another one finds nothing of its own.
  func account() async throws -> String? { "\(session.account.userId)-\(session.account.local)" }

  func random(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate] {
    let pick: DatabaseWidgetPhotos.Pick
    switch key {
    case .all, .memories: pick = .all
    case .favorites: pick = .favorites
    case let .album(id): pick = .album(id)
    case let .space(id): pick = .space(id)
    case let .person(id): pick = .person(id)
    case let .spacePerson(space, person): pick = .spacePerson(space: space, person: person)
    }
    return candidates(try await photos.random(pick, owner: session.account.userId, count: count))
  }

  /// Today's memories in the server's order, the first photo of each before the second of any, so that every memory is on the
  /// shelf. Each photo carries its memory: its title, how long ago it was and how many photos it has, said in the app's language.
  func memories(count: Int) async throws -> [ShelfCandidate]? {
    guard let lane = memories.lane.value else { return nil }
    struct Said { let photo: RemoteId, caption: String, facts: ShelfMemory }
    let thisYear = CalendarDay(Date(), in: .autoupdatingCurrent).year
    var seen = Set<RemoteId>()
    let each = lane.map { memory -> [Said] in
      let first = memory.photos.first { $0.facts.kind == .image }
      let years = memory.kind == .onThisDay ? MemoryFacts(json: memory.data).year.map { thisYear - $0 }.flatMap { $0 > 0 ? $0 : nil } : nil
      let facts = ShelfMemory(
        id: memory.id, title: words.title(memory, photo: first), yearsAgo: years, count: memory.photos.count,
        yearsAgoText: years.map { strings(S.years_ago, ["years": .number($0)]) },
        countText: strings(S.memory_assets_count, ["count": .number(memory.photos.count)])
      )
      return memory.photos.compactMap { photo -> Said? in
        guard photo.facts.kind == .image, let id = photo.id, seen.insert(id).inserted else { return nil }
        return Said(photo: id, caption: words.title(memory, photo: photo), facts: facts)
      }
    }
    let said = ShelfMemories.interleaved(each, count: count)
    // As the database has them now: a memory's photo is the viewer's own and in their timeline, or it is not shown.
    let now = Dictionary(candidates(try await photos.rows(said.map(\.photo))).map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
    return said.compactMap { one in
      guard var candidate = now[one.photo] else { return nil }
      candidate.caption = one.caption
      candidate.memory = one.facts.id
      candidate.memoryFacts = one.facts
      return candidate
    }
  }

  func recheck(_ key: ShelfKey, _ ids: [RemoteId]) async throws -> [ShelfCandidate] {
    let viewer = session.account.userId
    switch key {
    case let .album(album): return candidates(try await photos.rows(ids, album: album))
    // Only while the viewer is in the Space: left, nothing of it stays.
    case let .space(space): return candidates(try await photos.rows(ids, space: space, viewer: viewer))
    case let .spacePerson(space, person): return candidates(try await photos.rows(ids, space: space, person: person, viewer: viewer))
    // Only while they are still of the person, who is not hidden.
    case let .person(person): return candidates(try await photos.rows(ids, person: person, viewer: viewer))
    case .all, .favorites, .memories: return candidates(try await photos.rows(ids))
    }
  }

  func picture(_ candidate: ShelfCandidate, side: Int) async throws -> CGImage {
    guard let facts = facts.withLock({ $0[candidate.id] }) else { throw ImageError.missing }
    // A card: the device's copy or the server's preview, never a download from iCloud for a widget.
    return try await loader.load(ImageRequest(facts, .card, side: side)).image
  }

  /// The city, else the country: a widget has room for one line.
  static func place(city: String?, country: String?) -> String? {
    func given(_ text: String?) -> String? { text.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } }
    return given(city) ?? given(country)
  }

  private func candidates(_ rows: [WidgetPhotoRow]) -> [ShelfCandidate] {
    rows.compactMap { row in
      guard let id = row.facts.ref.remote else { return nil }
      facts.withLock { $0[id] = row.facts }
      let isOwn = row.facts.owner == session.account.userId
      return ShelfCandidate(
        id: id, version: row.facts.contentVersion, isImage: row.facts.kind == .image, visibility: .init(rawValue: row.visibility),
        isTrashed: row.isTrashed, isOwn: isOwn, isFavorite: row.isFavorite, ownerName: isOwn ? nil : row.ownerName, takenAt: row.takenAt,
        place: Self.place(city: row.city, country: row.country)
      )
    }
  }
}
