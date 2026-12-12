import CoreModel
@testable import FeatureSearch
import Foundation
import Testing

/// Acting from the field (search spec 6.7.1, C8, slice 21i): each action runs through App's hooks. A picker opens on the photos
/// acted on; adding and creating run on them; the toast says how it went; done, the selection clears and the search stays.
@MainActor
struct TypingActsTests {
  static let summer = RemoteId(high: 1, low: 3), family = RemoteId(high: 2, low: 1)
  static let refs = (1...3).compactMap { AssetRef(row: RowKey(low: Int64($0)), remote: RemoteId(high: 1, low: UInt64($0))) }

  /// What App was asked.
  final class App {
    var loaded: [TypingTarget] = []
    var added: [(photos: [AssetRef], into: RemoteId, space: Bool)] = []
    var created: [(photos: [AssetRef], name: String)] = []
    var said: [String] = []
    var asked: [Int] = []
    var cleared = 0
    var finished = 0
    var answer = SearchActOutcome("Added 3 photos to Summer 2024", isDone: true)
    var agrees = true
  }

  func typing(_ app: App) -> TypingModel {
    let typing = TypingModel()
    typing.change = { _ in }
    typing.scopes = {
      [SearchScopeEntry(.album(Self.summer), name: "Summer 2024", count: 388, canAdd: true),
       SearchScopeEntry(.space(Self.family), name: "Family", count: 20, canAdd: true)]
    }
    var acts = SearchActs()
    acts.photos = { target in
      app.loaded.append(target)
      return Self.refs
    }
    acts.addToAlbum = { photos, id in
      app.added.append((photos, id, false))
      return app.answer
    }
    acts.addToSpace = { photos, id in
      app.added.append((photos, id, true))
      return app.answer
    }
    acts.createAlbum = { photos, name in
      app.created.append((photos, name))
      return SearchActOutcome("Created “\(name)”", isDone: true)
    }
    acts.ask = { n in
      app.asked.append(n)
      return app.agrees
    }
    acts.say = { app.said.append($0) }
    acts.done = { app.cleared += 1 }
    typing.acts = acts
    typing.finished = { app.finished += 1 }
    typing.adds = { .albumsAndSpaces }
    typing.selectionActions = { TypingAction.selection([]) }
    return typing
  }

  let session = SearchSession(place: "photos", depth: 0, scope: .photos())

  /// The results actions App lists (U10): with App's hooks wired, "Add all N to an album…" opens the album picker on the
  /// results and "New album from these N" the new album's name, never greyed; Slideshow is listed only where App runs it, and
  /// Go to only where App opens pages. Nothing is greyed for want of a run.
  @Test func theResultsActionsRunOrAreLeftOut() throws {
    let app = App(), typing = typing(app)
    typing.actions = TypingAction.standard
    typing.open = { _ in }
    typing.text = ">"
    func rows() -> [TypingItem] {
      typing.sections(typing.context(session, options: SearchOptions(), server: nil, selected: 0, total: 400)).flatMap(\.items)
    }
    #expect(rows().map(\.id) == [
      "action-addAllToAlbum", "action-newAlbumFromResults", "action-go:settings", "action-go:trash", "action-go:backup",
      "action-go:map", "action-go:people", "action-go:places", "action-go:favorites", "action-go:archive",
    ])
    #expect(rows().allSatisfy { !$0.isGreyed && $0.primary != nil })
    typing.runs["selectAll"] = {}
    typing.runs["slideshowResults"] = {}
    #expect(rows().prefix(4).map(\.id) == ["action-selectAll", "action-addAllToAlbum", "action-newAlbumFromResults", "action-slideshowResults"])
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 0, total: 400)
    typing.perform(try #require(rows().first { $0.id == "action-addAllToAlbum" }?.primary), context: context)
    #expect(typing.panel == TypingSubpanel(TypingSubpanel.pickAlbum, target: .results(400)))
    typing.closePanel()
    typing.text = ">"
    typing.perform(try #require(rows().first { $0.id == "action-newAlbumFromResults" }?.primary), context: context)
    #expect(typing.panel == TypingSubpanel(TypingSubpanel.createAlbum, target: .results(400)))
  }

  /// Given the app offline, then what needs the server is greyed and says why; Select all and Go to need no server.
  @Test func offlineActionsSayWhy() {
    let app = App(), typing = typing(app)
    typing.actions = TypingAction.standard
    typing.open = { _ in }
    typing.runs["selectAll"] = {}
    typing.text = ">"
    let rows = typing.sections(typing.context(session, options: SearchOptions(), server: nil, selected: 0, total: 400, isOffline: true))
      .flatMap(\.items)
    #expect(rows.filter(\.isGreyed).map(\.id) == ["action-addAllToAlbum", "action-newAlbumFromResults"])
    #expect(rows.filter(\.isGreyed).allSatisfy { $0.subtitle == .plain(.key("search_action_offline")) && $0.primary == nil })
    #expect(rows.filter { !$0.isGreyed }.allSatisfy { $0.subtitle == nil })
  }

  /// Given 12 photos selected, when Add to album… is run and Summer 2024 picked, then the selection's photos go there through
  /// App's hook, the toast says so, the picker closes, the selection clears and the keyboard goes; the search stays.
  @Test func addToAnAlbumRunsThroughTheHook() async {
    let app = App(), typing = typing(app)
    typing.text = ">add"
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 12, total: 400)
    typing.perform(.subpanel(TypingSubpanel.pickAlbum), context: context)
    #expect(typing.panel == TypingSubpanel(TypingSubpanel.pickAlbum, target: .selection(12)) && typing.text == "")
    let inPanel = typing.context(session, options: SearchOptions(), server: nil, selected: 12, total: 400)
    let rows = typing.sections(inPanel).flatMap(\.items)
    #expect(rows.map(\.primary).contains(.addTo(.album(Self.summer))))
    await typing.perform(.addTo(.album(Self.summer)), context: inPanel)?.value
    #expect(app.loaded == [.selection(12)] && app.added.map(\.into) == [Self.summer] && app.added.first?.photos == Self.refs)
    #expect(app.said == ["Added 3 photos to Summer 2024"])
    #expect(typing.panel == nil && app.cleared == 1 && app.finished == 1 && !typing.isActing)
  }

  /// Given an add that fails part-way, then the toast says what was done and what was not, and the picker and the selection
  /// stay, to try again.
  @Test func aPartWayFailureKeepsEverything() async {
    let app = App(), typing = typing(app)
    app.answer = SearchActOutcome("Added 2 of 3", isDone: false)
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 3, total: 400)
    typing.perform(.subpanel(TypingSubpanel.pickSpace), context: context)
    await typing.perform(.addTo(.space(Self.family)), context: context)?.value
    #expect(app.added.first.map { $0.space && $0.into == Self.family } == true)
    #expect(app.said == ["Added 2 of 3"] && typing.panel?.id == TypingSubpanel.pickSpace && app.cleared == 0 && app.finished == 0)
  }

  /// Given 5 photos selected of which 2 cannot be read any more, then the 3 are added and the toast says the 2 were not;
  /// given none that can be read, nothing is asked of the server, and the toast says so: nothing is skipped in silence.
  @Test func unreadPhotosAreSaid() async {
    let app = App(), typing = typing(app)
    typing.acts.missing = { "\($0) not read" }
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 5, total: 400)
    await typing.perform(.addTo(.album(Self.summer)), context: context)?.value
    #expect(app.added.first?.photos.count == 3 && app.said == ["Added 3 photos to Summer 2024. 2 not read"])
    typing.acts.photos = { _ in [] }
    await typing.perform(.addTo(.album(Self.summer)), context: context)?.value
    #expect(app.added.count == 1 && app.said.last == "5 not read")
  }

  /// Given "+ N" on an album row, with no picker open, then the selection goes straight there.
  @Test func plusNAddsTheSelection() async {
    let app = App(), typing = typing(app)
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 5, total: 400)
    await typing.perform(.addTo(.album(Self.summer)), context: context)?.value
    #expect(app.loaded == [.selection(5)] && app.added.count == 1 && app.cleared == 1)
  }

  /// Given nothing selected and 6,000 results, when "Add all" picks an album, then App asks first; declined, nothing is loaded
  /// or added; agreed, every result is loaded and added, and no selection is cleared.
  @Test func addingAllAsksAboveFiveThousand() async {
    let app = App(), typing = typing(app)
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 0, total: 6_000)
    typing.perform(.subpanel(TypingSubpanel.pickAlbum), context: context)
    #expect(typing.panel?.target == .results(6_000))
    app.agrees = false
    await typing.perform(.addTo(.album(Self.summer)), context: context)?.value
    #expect(app.asked == [6_000] && app.loaded.isEmpty && app.added.isEmpty && typing.panel != nil)
    app.agrees = true
    await typing.perform(.addTo(.album(Self.summer)), context: context)?.value
    #expect(app.loaded == [.results(6_000)] && app.added.count == 1 && app.cleared == 0 && typing.panel == nil)
  }

  /// Given Create album and a name typed, then Return creates it with the photos; the field empties and the picker closes.
  @Test func returnCreatesTheNamedAlbum() async throws {
    let app = App(), typing = typing(app)
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 12, total: 400)
    typing.perform(.subpanel(TypingSubpanel.createAlbum), context: context)
    typing.text = "Road trip"
    let named = typing.context(session, options: SearchOptions(), server: nil, selected: 12, total: 400)
    #expect(!typing.returnKey(named), "the keyboard stays until it is made")
    try await Task.sleep(for: .milliseconds(50))
    #expect(app.created.map(\.name) == ["Road trip"] && app.created.first?.photos == Self.refs)
    #expect(app.said == ["Created “Road trip”"] && typing.panel == nil && typing.text == "")
  }

  /// Given the album picker, when New album… is tapped after typing a name, then the name stays; the way back empties it.
  @Test func newAlbumKeepsTheTypedName() {
    let app = App(), typing = typing(app)
    let context = typing.context(session, options: SearchOptions(), server: nil, selected: 2, total: 400)
    typing.perform(.subpanel(TypingSubpanel.pickAlbum), context: context)
    typing.text = "Road"
    typing.perform(.subpanel(TypingSubpanel.createAlbum), context: context)
    #expect(typing.panel?.id == TypingSubpanel.createAlbum && typing.text == "Road" && typing.panel?.target == .selection(2))
    typing.perform(.closePanel)
    #expect(typing.panel == nil && typing.text == "")
  }

  /// Given App with no way to add to spaces, then the space picker and "+ N" on spaces are not runnable; without the photos'
  /// reader, no picker is.
  @Test func pickersNeedTheirHooks() {
    let app = App(), typing = typing(app)
    typing.acts.addToSpace = nil
    let c = typing.context(session, options: SearchOptions(), server: nil, selected: 2, total: 400)
    #expect(c.canRun(.subpanel(TypingSubpanel.pickAlbum)) && !c.canRun(.subpanel(TypingSubpanel.pickSpace)))
    #expect(c.canRun(.addTo(.album(Self.summer))) && !c.canRun(.addTo(.space(Self.family))))
    typing.acts.photos = nil
    let none = typing.context(session, options: SearchOptions(), server: nil, selected: 2, total: 400)
    #expect(!none.canRun(.subpanel(TypingSubpanel.pickAlbum)) && !none.canRun(.create("x")))
  }
}
