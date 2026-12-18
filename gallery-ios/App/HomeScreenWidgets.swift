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
    /// Space people's photos as the server listed them in a background run (`spacePersonPhotos`), by source identity.
    var spacePersonPhotos: [String: [RemoteId]] = [:]
    /// This phone's backup, and when the server last accepted an upload of the account.
    var backup: LiveValue<BackupStatus?>?
    var lastUpload: (@Sendable (AccountKey) async -> Int64?)?
    /// The backup's state and reason as last written, so that an upload's progress does not read the shelf.
    var backupState: String?
  }

  private let keeper: ShelfKeeper
  private let photos: DatabaseWidgetPhotos
  private let sessions: SessionManager
  private let memories: any Memories
  private let loader: ImageLoader
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let log: FileLog
  /// The Spaces list again from the server (`GET /shared-spaces`), with their new counts.
  private let refreshSpaces: @Sendable () async -> Void
  /// Every change to the Spaces as the app shows them, the server's words included.
  private let spaceChanges: @Sendable () -> AsyncStream<SpacesState>
  /// Whether the server has cleanup, as the overview's probe reads it from the server's version.
  private let cleanupKind: @Sendable () -> CleanupServerKind
  private let state: Mutex<State>
  /// New photos at most this often while the library changes; a refresh run brings new ones anyway.
  static let fresh: Int64 = 30 * 60_000
  /// The server is asked about the shelf's photos at every run, but not more often than this while a sync writes.
  static let checkEvery: Int64 = 60_000

  static func folder() -> ShelfFolder? { ShelfFolder.appGroup(AppBase.info("AppGroup")) }

  init(
    _ keeper: ShelfKeeper, _ db: CoreDatabase, _ sessions: SessionManager, _ memories: any Memories, _ loader: ImageLoader,
    transport: @escaping @Sendable (Session) -> any HTTPTransport, strings: Strings, log: FileLog,
    refreshSpaces: @escaping @Sendable () async -> Void = {}, spaceChanges: @escaping @Sendable () -> AsyncStream<SpacesState> = { AsyncStream { $0.finish() } },
    cleanupKind: @escaping @Sendable () -> CleanupServerKind = { .unknown }
  ) {
    self.cleanupKind = cleanupKind
    self.refreshSpaces = refreshSpaces
    self.spaceChanges = spaceChanges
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
          await showShortcuts()
        } else {
          // The end hook has cleared it; this covers a start after the app was ended halfway through one.
          state.withLock { state in
            state.preparedAt = nil
            state.triedAt = nil
            state.checkedAt = nil
            state.spacePersonPhotos = [:]
          }
          do { try await keeper.clear() } catch { log.error("widgets", "clear", error) }
          WidgetCenter.shared.reloadAllTimelines()
          await showShortcuts()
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
      // What Space pulse shows: a new count, someone who added, a Space opened. Only while one is placed.
      var shown: [WidgetPulseFacts]?
      for await spaces in spaceChanges() {
        guard case let .ready(all) = spaces else { continue }
        let now = all.map(WidgetPulseFacts.init)
        guard now != shown else { continue }
        let isFirst = shown == nil
        shown = now
        // The icon's shortcut to the Space with the most new photos, whatever widgets are placed.
        await showShortcuts()
        if !isFirst, await !placedKinds().isDisjoint(with: [WidgetKinds.pulse, WidgetKinds.mosaic]) { await refresh() }
      }
    }
    Task { [self] in
      for await up in foreground.values() where up {
        if await isDue() { await refresh() } else { await check(force: true) }
      }
    }
  }

  /// Backup's: the engine's status, written to the shelf with every write and at once when its state changes (the Backup
  /// widget is reloaded only then: its counts move with the upload extension's own file).
  func follow(backup status: LiveValue<BackupStatus?>, lastUpload: @escaping @Sendable (AccountKey) async -> Int64?) {
    state.withLock { state in
      state.backup = status
      state.lastUpload = lastUpload
    }
    Task { [self] in
      for await now in status.values() { await noteBackup(now) }
    }
  }

  private func noteBackup(_ status: BackupStatus?) async {
    guard case let .active(session) = sessions.state.value else { return }
    let (strings, lastUpload) = state.withLock { ($0.strings, $0.lastUpload) }
    let made = Self.shelfBackup(status, lastUpload: nil, strings)
    let said = made.map { "\($0.state.name) \($0.reason ?? "")" }
    let changed = state.withLock { state in
      defer { state.backupState = said }
      return state.backupState != said
    }
    guard changed else { return }
    var backup = made
    backup?.lastUploadAt = await lastUpload?(session.account)
    let before = keeper.folder.shelf()
    do {
      if try await keeper.setBackup(backup) { reload(after: before) }
    } catch {
      log.error("widgets", "backup", error)
    }
  }

  /// What the Backup widget shows of the engine's status (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"). The
  /// reason is said here, in the app's words, as the backup screen says it briefly.
  static func shelfBackup(_ status: BackupStatus?, lastUpload: Int64?, _ strings: Strings) -> ShelfBackup? {
    guard let status, let totals = status.totals else { return nil }
    let done = min(totals.total, totals.backedUp + totals.inServerTrash + totals.confirming + totals.keptAsDuplicate + totals.keptOff)
    var backup = ShelfBackup(total: totals.total, done: done, waiting: totals.waiting, state: .idle, lastUploadAt: lastUpload)
    func stop(_ state: ShelfBackup.State, _ reason: String?) {
      backup.state = state
      backup.reason = reason
    }
    switch status.reason {
    case .signedOut?, .signedOutByServer?: return nil
    case .off?: stop(.off, nil)
    case .noWiFi? where totals.waiting > 0: stop(.paused, strings(S.picture_cache_rest_network))
    case .offline?: stop(.paused, strings(S.offline))
    case .serverUnreachable?, .notThisServer?: stop(.failed, strings(S.server_offline))
    case .serverTrouble?: stop(.failed, strings(S.backup_say_trouble))
    case .quotaFull?: stop(.failed, strings(S.backup_say_quota, ["count": .number(totals.waiting)]))
    case .deviceFull?: stop(.failed, strings(S.backup_say_device_full))
    case .noPhotoAccess?: stop(.failed, strings(S.backup_detail_device_no_access))
    case .cannotReadServer?: stop(.failed, strings(S.backup_say_cannot_read))
    case .networkNotApproved?, .localNetworkNotAllowed?: stop(.failed, strings(S.backup_say_new_network))
    default:
      if case let .failed(count) = status.sentence {
        stop(.failed, strings(S.backup_say_failed, ["count": .number(count)]))
      } else {
        backup.state = status.running.isEmpty ? .idle : .running
      }
    }
    return backup
  }

  /// The language changed: captions are said again.
  func speak(_ strings: Strings) {
    state.withLock { state in
      state.strings = strings
      state.reloadAll = true
    }
    Task {
      await refresh()
      await showShortcuts()
    }
  }

  /// In the system's refresh and processing runs: new photos, if the last are not new; the server asked about those there are.
  func refreshInBackground() async {
    // The first run after local midnight fetches today's memories again (`specs/2026-12-15-native-widgets-design.md`,
    // "2. On this day"); the lane's change writes the shelf.
    let laneDay = state.withLock { $0.laneDay }
    let kinds = await placedKinds()
    if ShelfMemories.isStale(fetchedOn: laneDay, now: Date(), in: .autoupdatingCurrent), kinds.contains(WidgetKinds.memories) {
      await fetchLane()
    }
    var fetched = false
    // Space pulse's counts and the mosaic's who and when are the server's: asked again only while one is placed.
    if kinds.contains(WidgetKinds.pulse) || kinds.contains(WidgetKinds.mosaic) {
      await refreshSpaces()
      fetched = true
    }
    // A Space person's photos, for a photo frame or a person widget set to them.
    if !kinds.isDisjoint(with: [WidgetKinds.random, WidgetKinds.person]), await fetchSpacePeoplesPhotos() { fetched = true }
    // Birthdays are the People list's, asked again at each run while a Birthdays widget is placed (the write asks it).
    if kinds.contains(WidgetKinds.birthdays) { fetched = true }
    // Cleanup's figures are the overview's calls, made at each run while a Cleanup widget is placed (the write makes them).
    if kinds.contains(WidgetKinds.cleanup) { fetched = true }
    let due = await isDue()
    if fetched || due { await refresh() } else { await check(force: true) }
  }

  /// The app icon's shortcuts (`AppShortcuts`): the Space among them is the one with the most new photos, from the same facts as
  /// Space pulse's. Signed out, none: a Space's name is the account's.
  private func showShortcuts() async {
    let strings = state.withLock { $0.strings }
    var spaces: [(id: RemoteId, facts: ShelfFacts)]?
    if case let .active(session) = sessions.state.value {
      let listed = (try? await photos.pulse(session.account)) ?? []
      spaces = listed.map { space in
        (space.id, ShelfFacts(
          name: space.name, newCount: space.newPhotos, lastActivityAt: space.lastActivityAt, neverOpened: space.neverOpened ? true : nil
        ))
      }
    }
    let items = WidgetPlanner.shortcuts(spaces: spaces)
    await MainActor.run { AppShortcuts.show(items, strings: strings) }
  }

  /// The kinds of the widgets placed now.
  private func placedKinds() async -> Set<String> {
    Set((try? await WidgetCenter.shared.currentConfigurations().map(\.kind)) ?? [])
  }


  /// A photo frame set to somebody of a Space shows what the server lists of them: the people of Spaces synced here may not
  /// have all their faces (`specs/2026-12-15-native-widgets-design.md`, "Who writes, and when"). At most `ShelfBounds.albums`
  /// of them a run, those asked for last first. True: one was listed.
  private func fetchSpacePeoplesPhotos() async -> Bool {
    guard case let .active(session) = sessions.state.value else { return false }
    let at = now, bounds = ShelfBounds.standard
    let wanted = keeper.folder.wishes().filter { at - $0.value < bounds.wishAge }.sorted { $0.value > $1.value }.compactMap { wish in
      if case let .spacePerson(space, person) = wish.key { (wish.key.identity, space, person) } else { nil }
    }.prefix(bounds.albums)
    guard !wanted.isEmpty else { return false }
    let api = SharedSpacesAPI(ApiCaller(transport(session)))
    var listed: [String: [RemoteId]] = [:]
    for (identity, space, person) in wanted {
      do {
        listed[identity] = try await api.getSpacePersonAssets(id: "\(space)", personId: "\(person)").compactMap(RemoteId.init)
      } catch {
        log.error("widgets", "space person photos", error)
      }
    }
    guard !listed.isEmpty, sessions.state.value == .active(session) else { return false }
    state.withLock { $0.spacePersonPhotos.merge(listed) { _, new in new } }
    return true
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
    let (strings, listed) = state.withLock { ($0.strings, $0.spacePersonPhotos) }
    let library = ShelfSource(session, photos, memories, loader, strings, listed: listed, kinds: await placedKinds())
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
    let (strings, listed, status, lastUpload) = state.withLock { state in
      state.triedAt = now
      return (state.strings, state.spacePersonPhotos, state.backup?.value, state.lastUpload)
    }
    var backup = Self.shelfBackup(status, lastUpload: nil, strings)
    if backup != nil { backup?.lastUploadAt = await lastUpload?(session.account) }
    let library = ShelfSource(
      session, photos, memories, loader, strings, listed: listed, backup: backup, kinds: await placedKinds(),
      people: PeopleCalls(ApiCaller(transport(session))), cleanup: CleanupCalls(ApiCaller(transport(session))), cleanupKind: cleanupKind
    )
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
  /// Space people's photos as the server listed them, by source identity.
  private let listed: [String: [RemoteId]]
  private let backupNow: ShelfBackup?
  /// The kinds of the widgets placed: a mosaic's newest and a person's facts are fetched only while one is.
  private let kinds: Set<String>
  /// Each person's face version, as `person` or `birthdays` read it, so that the face fetched is the one of that version.
  private let faceVersions = Mutex<[String: Int64]>([:])
  /// The server's people, for the Birthdays widget's lists; nil where none is asked (a sweep).
  private let people: (any PeopleServer)?
  /// Cleanup's calls, for the Cleanup widget's figures; nil where none is asked (a sweep).
  private let cleanupCalls: CleanupCalls?
  private let cleanupKind: @Sendable () -> CleanupServerKind

  init(
    _ session: Session, _ photos: DatabaseWidgetPhotos, _ memories: any Memories, _ loader: ImageLoader, _ strings: Strings,
    listed: [String: [RemoteId]] = [:], backup: ShelfBackup? = nil, kinds: Set<String> = [], people: (any PeopleServer)? = nil,
    cleanup: CleanupCalls? = nil, cleanupKind: @escaping @Sendable () -> CleanupServerKind = { .unknown }
  ) {
    self.people = people
    cleanupCalls = cleanup
    self.cleanupKind = cleanupKind
    self.listed = listed
    self.kinds = kinds
    backupNow = backup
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

  /// A Space's name and colour, for its badge; an album's name and count, for the mosaic.
  func facts(_ key: ShelfKey) async throws -> ShelfFacts? {
    if case let .album(id) = key {
      guard let album = try await photos.albums().first(where: { $0.id == id }) else { return nil }
      return ShelfFacts(name: album.name, count: try await photos.albumCount(id))
    }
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
    case let .spacePerson(space, person):
      // As the server listed them, while still in the Space; else as far as their faces are synced here.
      if let ids = listed[key.source.identity] {
        return candidates(try await photos.rows(Array(ids.shuffled().prefix(count)), space: space, viewer: session.account.userId))
      }
      pick = .spacePerson(space: space, person: person)
    }
    return candidates(try await photos.random(pick, owner: session.account.userId, count: count))
  }

  func backup() async throws -> ShelfBackup? { backupNow }

  /// An album's or a Space's newest by upload, while a mosaic is placed.
  func newest(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate]? {
    guard kinds.contains(WidgetKinds.mosaic) else { return nil }
    switch key {
    case let .album(id): return candidates(try await photos.newest(.album(id), owner: session.account.userId, count: count))
    case let .space(id): return candidates(try await photos.newest(.space(id), owner: session.account.userId, count: count))
    default: return nil
    }
  }

  /// Somebody a person widget is set to, while one is placed: as the People page shows them, and for somebody of a Space their
  /// photos as the server listed them where it did.
  func person(_ key: ShelfKey) async throws -> ShelfPerson? {
    guard kinds.contains(WidgetKinds.person) else { return nil }
    let pick: DatabaseWidgetPhotos.Pick
    switch key {
    case let .person(id): pick = .person(id)
    case let .spacePerson(space, person): pick = .spacePerson(space: space, person: person)
    default: return nil
    }
    let since = Int64(Date().timeIntervalSince1970 * 1000) - 7 * 86_400_000
    guard let found = try await photos.personFacts(pick, viewer: session.account.userId, since: since, listed: listed[key.source.identity])
    else { return nil }
    faceVersions.withLock { $0[key.name] = found.updatedAt }
    let facts = ShelfFacts(name: found.name, count: found.count, birthDate: found.birthDate, addedThisWeek: found.addedThisWeek)
    return ShelfPerson(facts: facts, recent: candidates(found.recent), faceVersion: found.updatedAt)
  }

  /// A Birthdays widget's list, while one is placed: the People list (`GET /people?withSharedSpaces=true&withHidden=false`, the
  /// viewer's own people and pets and those of Spaces shown in the timeline, as the People page has them), or one Space's people.
  /// Only the named with a birth date; a Space person carries their Space's name.
  func birthdays(_ list: WidgetSource) async throws -> [ShelfBirthdayPerson]? {
    guard kinds.contains(WidgetKinds.birthdays), let people else { return nil }
    let found: [Person]
    switch list {
    case .birthdays(nil): found = try await people.everybody(.all)
    case let .birthdays(.space(id)?): found = try await people.people(of: id, .all)
    default: return nil
    }
    let spaces = try await photos.spaces(of: session.account.userId)
    let names = Dictionary(spaces.map { ($0.id, $0.name) }, uniquingKeysWith: { a, _ in a })
    return found.compactMap { person in
      guard person.hasName, let birth = person.birthDate else { return nil }
      let key: ShelfKey = person.ref.space.map { .spacePerson(space: $0, person: person.ref.id) } ?? .person(person.ref.id)
      let version = Self.version(person.updatedAt)
      faceVersions.withLock { $0[key.name] = version }
      let birthday = ShelfBirthday(
        identity: key.name, name: person.name, birthDate: birth.wire, spaceName: person.ref.space.flatMap { names[$0] },
        isPet: person.isPet ? true : nil, isFavorite: person.isFavorite ? true : nil
      )
      return ShelfBirthdayPerson(birthday: birthday, faceVersion: version)
    }
  }

  /// The Cleanup overview's figures, while a Cleanup widget is placed: its calls, without filters (`OverviewModel.loadRest`).
  func cleanup() async throws -> ShelfCleanupFound? {
    guard kinds.contains(WidgetKinds.cleanup), let calls = cleanupCalls else { return nil }
    return try await ShelfCleanupFetch.fetch(kind: cleanupKind(), count: { try await calls.count($0) }, cover: { try await calls.cover($0) })
  }

  /// The server's `updatedAt` in epoch milliseconds, the face's version; 0 where it says none.
  static func version(_ updatedAt: String?) -> Int64 {
    guard let updatedAt else { return 0 }
    let date = (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(updatedAt))
      ?? (try? Date.ISO8601FormatStyle().parse(updatedAt))
    return date.map { Int64($0.timeIntervalSince1970 * 1000) } ?? 0
  }

  /// Their face as the People page draws it: somebody of a Space from the Space's endpoint, which asks for membership.
  func face(_ key: ShelfKey, side: Int) async throws -> CGImage {
    let version = faceVersions.withLock { $0[key.name] }
    let subject: ImageSubject
    switch key {
    case let .person(id): subject = .face(id, updatedAt: version)
    case let .spacePerson(space, person): subject = .face(person, space: space, updatedAt: version)
    default: throw ImageError.missing
    }
    return try await loader.load(ImageRequest(subject, .cell, side: side)).image
  }

  /// Every Space the viewer is in, with its cover and newest photos.
  func pulse() async throws -> [ShelfPulseSpace] {
    try await photos.pulse(session.account).map { space in
      let facts = ShelfFacts(
        name: space.name, color: space.color, count: space.photos, newCount: space.newPhotos,
        lastContributor: space.contributor.map { ShelfContributor(id: $0.id, name: $0.name, color: $0.color) },
        lastActivityAt: space.lastActivityAt, neverOpened: space.neverOpened ? true : nil
      )
      return ShelfPulseSpace(
        space: space.id, facts: facts, cover: space.cover.flatMap { candidates([$0]).first }, recent: candidates(space.recent)
      )
    }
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
    case let .spacePerson(space, person):
      if let listed = listed[key.source.identity] {
        let of = Set(listed)
        return candidates(try await photos.rows(ids.filter(of.contains), space: space, viewer: viewer))
      }
      return candidates(try await photos.rows(ids, space: space, person: person, viewer: viewer))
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

/// What Space pulse shows of a Space, to tell whether it changed.
private struct WidgetPulseFacts: Hashable {
  let id: RemoteId
  let name: String
  let newPhotos: Int?
  let lastContributor: String?
  let lastActivityAt: Int64?
  let photos: Int

  init(_ space: Space) {
    id = space.id
    name = space.name
    newPhotos = space.newPhotos
    lastContributor = space.lastContributor
    lastActivityAt = space.lastActivityAt
    photos = space.photos
  }
}
