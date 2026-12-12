import CoreAPI
@testable import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import FeatureAlbums
@testable import FeatureSearch
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIDesign
@testable import UITimeline

private let servers = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }

/// Acting from the field through every seam (search spec 6.7.1, 6.10, slice 21i), against a real throwaway Gallery server
/// (`gallery-android/tools/testserver.sh`, `GNA_SET=ios-search GNA_PORT_OFFSET=1300 … up gallery`, then
/// `GNA_SET=ios-search GNA_TESTSERVERS=1300 swift test --filter SearchActionFlowServerTests`): the Library's search results,
/// none of them synced on this phone, selected and read as a selection reads them; `>` lists Add to album…, its picker lists
/// the album, typed text narrows it, and the row runs the C8 hook, which puts the photos there through `SyncedAlbums` and the
/// server's `PUT /albums/{id}/assets`. The toast says so, the selection clears, the picker closes, the search stays, and the
/// server has them. Adding them again says they were there already; creating an album by the typed name makes it with them.
@MainActor
@Suite(.serialized, .enabled(if: servers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct SearchActionFlowServerTests {
  let en = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

  /// Keeps what a session store would, in memory.
  final class Store: SessionStore {
    private let kept = Mutex(StoredSession())
    func load() async throws -> StoredSession { kept.withLock { $0 } }
    func save(_ stored: StoredSession) async throws { kept.withLock { $0 = stored } }
    func destroySecret(_: SessionEnd) async throws { kept.withLock { $0.secret = nil } }
  }

  @Test func selectedResultsGoIntoAnAlbumFromTheField() async throws {
    let address = SearchFlowServerTests.address(24811)
    let maria = try await SearchFlowServerTests.newUser(address, "Maria")
    let a = try await maria.upload("lake.png", at: "2024-06-03T10:00:00.000Z")
    let b = try await maria.upload("pass.png", at: "2024-06-02T10:00:00.000Z")
    let c = try await maria.upload("hut.png", at: "2023-09-10T10:00:00.000Z")
    let made = try #require(try await maria.json("POST", "albums", ["albumName": "Summer 2024"]) as? [String: Any])
    let album = try #require((made["id"] as? String).flatMap(RemoteId.init))

    // This phone, signed in as Maria, has synced nothing: every result is a server row.
    let device = try await Device(user: maria.id)
    defer { Task { await device.close() } }
    let sessions = try await SessionManager.restore(Store(), hooks: []) { Issue.record($0) }
    let signedIn = try await sessions.signIn(
      AccountKey(userId: maria.id, local: "here"),
      SessionSecret(endpoint: address, token: maria.token, user: SignedInUser(name: "Maria", email: "maria@test.local")))
    #expect(signedIn == device.session, "the database's session is the signed-in one")
    let log = FileLog(folder: device.folder.appendingPathComponent("log"), redactor: Redactor())
    let albums = SyncedAlbums(sessions, device.db, log: log, transport: { _ in maria }) {}

    // The Library's results, as the grid reads them.
    let rows = ServerRows(), calls = SearchCalls(ApiCaller(maria))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: rows)
    ports.zone = { device.zone }
    let feature = SearchFeature(ports)
    let server = await feature.capabilities()
    let source = feature.timeline(.photos(), SearchState(), on: server, beside: .main(.both))
    try await SearchFlowServerTests.indexed(calls, source.plan, 3)
    let shown = try #require(await states(of: source) { $0.count == 3 }.last)
    let keys = (0..<3).map { shown.key($0) }
    #expect(keys == [RowKey(server: a), RowKey(server: b), RowKey(server: c)])

    // Two of them selected, read as the selection's facts read them: from the answer, never skipped.
    let chosen = [keys[0], keys[1]]
    let selection = ServerRowsSelection(DatabaseViewerLibrary(device.db), rows: rows)

    // Typing, as App wires it.
    let session = SearchSession(place: "photos", depth: 0, scope: .photos())
    let typing = TypingModel()
    typing.change = { _ in }
    // Picking an album moves the search there (21h); here only the rows' "+ N" matter.
    typing.moveScope = { _ in }
    typing.scopes = { [SearchScopeEntry(.album(album), name: "Summer 2024", count: 0, canAdd: true)] }
    typing.adds = { .albumsAndSpaces }
    typing.selectionActions = { TypingAction.selection([SelectionActionEntry("share", title: .verbatim("Share"), icon: "square.and.arrow.up")]) }
    let toasts = Toasts(), en = en
    var cleared = 0, finished = 0, loaded: [TypingTarget] = []
    var acts = SearchActs()
    acts.photos = { target in
      loaded.append(target)
      return ((try? await selection.rows(of: chosen)) ?? []).map(\.ref)
    }
    acts.addToAlbum = { photos, id in
      let done = await AlbumAdding.add(photos, to: id, named: "Summer 2024", via: albums, en)
      return SearchActOutcome(done.text, isDone: done.isDone)
    }
    acts.createAlbum = { photos, name in
      let done = await AlbumAdding.create(name, with: photos, via: albums, en)
      return SearchActOutcome(done.text, isDone: done.isDone)
    }
    acts.say = { toasts.say($0) }
    acts.done = { cleared += 1 }
    typing.acts = acts
    typing.finished = { finished += 1 }
    func context() -> TypingContext { typing.context(session, options: SearchOptions(), server: server, selected: 2, total: 3) }
    func row(_ effect: TypingEffect) throws -> TypingEffect {
      try #require(typing.sections(context()).flatMap(\.items).first { $0.primary == effect }?.primary, "\(effect) listed")
    }

    // `>` → Add to album… → "sum" → Summer 2024.
    typing.text = ">add"
    typing.perform(try row(.subpanel(TypingSubpanel.pickAlbum)), context: context())
    #expect(typing.panel?.target == .selection(2))
    typing.text = "sum"
    await typing.perform(try row(.addTo(.album(album))), context: context())?.value
    #expect(loaded == [.selection(2)])
    #expect(toasts.current?.text == "Added to Summer 2024")
    #expect(cleared == 1 && finished == 1 && typing.panel == nil && typing.text == "")
    let there = try #require(try await maria.json("POST", "search/metadata", ["albumIds": ["\(album)"]]) as? [String: Any])
    let found = ((there["assets"] as? [String: Any])?["items"] as? [[String: Any]] ?? []).compactMap { $0["id"] as? String }
    #expect(Set(found) == ["\(a)", "\(b)"], "the server has them, and only them")

    // The same two again, by "+ N" on the album's row: the server had them already, which is said, and is done.
    typing.text = "sum"
    let plus = try #require(typing.sections(context()).flatMap(\.items).first { $0.primary == .moveScope(.album(album)) }?.secondary.first)
    await typing.perform(plus, context: context())?.value
    #expect(toasts.current?.text == "Already in Summer 2024")
    #expect(cleared == 2)

    // Create album, named by the text: the server makes it with them.
    typing.perform(.subpanel(TypingSubpanel.createAlbum), context: context())
    typing.text = "Road trip"
    #expect(!typing.returnKey(context()))
    for _ in 0..<100 where toasts.current?.text.hasPrefix("Created") != true { try await Task.sleep(for: .milliseconds(50)) }
    #expect(toasts.current?.text == "Created “Road trip” with 2 photos")
    let all = try #require(try await maria.json("GET", "albums") as? [[String: Any]])
    let road = try #require(all.first { $0["albumName"] as? String == "Road trip" })
    #expect(road["assetCount"] as? Int == 2)
  }
}
