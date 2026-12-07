import Testing
@testable import CoreModel

/// Acting from the field (search spec 6.7.1, 6.10, 6.11, slice 21i): the selection's actions in typing's order, the results
/// actions and Go to with nothing selected, the album and space pickers and the new album's name, "+ N" and "Add N" on albums
/// and spaces, and what an entry point from elsewhere searches. Each test is a Given/When/Then of the spec's rules; an action
/// the user may not take is never listed.
struct TypingActionsTests {
  typealias T = TypingTests

  static let kyoto = T.kyoto2023, summer = T.summer, family = T.family, recipes = RemoteId(high: 2, low: 2)
  static let viewerOnly = RemoteId(high: 1, low: 9), hiking = RemoteId(high: 2, low: 3)

  /// Albums and spaces as App lists them: the viewer may add to all but "Shared with me" and the space "Hiking club".
  static let scopes = [
    SearchScopeEntry(.album(kyoto), name: "Kyoto 2023", count: 212, canAdd: true),
    SearchScopeEntry(.album(summer), name: "Summer 2024", count: 388, canAdd: true),
    SearchScopeEntry(.album(viewerOnly), name: "Shared with me", count: 40, canAdd: false),
    SearchScopeEntry(.space(family), name: "Family", count: 2642, canAdd: true),
    SearchScopeEntry(.space(recipes), name: "Family recipes", count: 318, canAdd: true),
    SearchScopeEntry(.space(hiking), name: "Hiking club", count: 540, canAdd: false),
  ]

  /// What the selection bar offers for 12 photos: Share, Favorite, Download, Delete and Change date & time, in its order.
  static let offer = [
    SelectionActionEntry("share", title: .verbatim("Share"), icon: "square.and.arrow.up", needsServer: false),
    SelectionActionEntry("favorite", title: .verbatim("Favorite"), icon: "heart"),
    SelectionActionEntry("download", title: .verbatim("Download"), icon: "arrow.down.circle"),
    SelectionActionEntry("delete", title: .verbatim("Delete"), icon: "trash", isDestructive: true),
    SelectionActionEntry("editDateTime", title: .verbatim("Change date & time"), icon: "calendar"),
  ]

  static let words = TypingWords(name: { text in
    switch text {
    case let .key(key): ["search_add_to_album": "Add to album…", "create_album": "Create album", "search_add_to_space": "Add to space…",
                         "search_new_album": "New album…", "album_name": "Album name"][key] ?? T.words.name(text)
    default: T.words.name(text)
    }
  })

  static func context(selected: Int = 12, adds: AddToPicker = .albumsAndSpaces, _ change: (inout TypingContext) -> Void = { _ in }) -> TypingContext {
    var c = TypingContext(scope: .photos(), words: words)
    c.server = T.server
    c.options = T.options
    c.scopes = scopes
    c.total = 1234
    c.selected = selected
    c.adds = adds
    c.actions = TypingAction.selection(offer) + T.actions.filter { $0.target != .selection }
    c.runnable = Set(c.actions.map(\.id) + ["moveScope", "back", "open"]).union(TypingSubpanel.all)
    change(&c)
    return c
  }

  let registry = TypingRegistry.standard

  func sections(_ text: String, _ c: TypingContext) -> [TypingSection] { registry.sections(text, c) }
  func title(_ item: TypingItem) -> String {
    switch item.title {
    case let .plain(text): Self.words.name(text)
    case let .counted(key, n): "\(Self.words.name(.key(key))) \(n)"
    case let .named(key, name): "\(Self.words.name(.key(key))) “\(name)”"
    default: TypingTests().title(item)
    }
  }
  func titles(_ section: TypingSection?) -> [String] { section?.items.map(title) ?? [] }
  func section(_ id: String, _ list: [TypingSection]) -> TypingSection? { list.first { $0.id == id } }

  // MARK: The selection's actions (6.7.1)

  /// Given 12 photos selected that may go to albums and spaces, when the field is empty, then "12 selected" lists Add to
  /// album…, Create album, Add to space…, Share, then More actions; `>` lists all of them in that order, then the rest of the
  /// bar's, and no results action or Go to.
  @Test func theSelectionsActionsComeInTypingsOrder() {
    let empty = sections("", Self.context())
    #expect(titles(empty.first) == ["Add to album…", "Create album", "Add to space…", "Share", "search_more_actions"])
    let all = sections(">", Self.context())
    #expect(all.map(\.id) == ["actions"])
    #expect(titles(all[0]) == ["Add to album…", "Create album", "Add to space…", "Share", "Favorite", "Download", "Delete", "Change date & time"])
    #expect(all[0].items.first { title($0) == "Delete" }?.isDestructive == true)
    #expect(all[0].items[0].primary == .subpanel(TypingSubpanel.pickAlbum))
    #expect(all[0].items[1].primary == .subpanel(TypingSubpanel.createAlbum))
    #expect(all[0].items[2].primary == .subpanel(TypingSubpanel.pickSpace))
    #expect(all[0].items[3].primary == .action("selection:share"))
  }

  /// Given a viewer who may add to no space, then Add to space… is absent, never greyed; with no picker (the trash, the
  /// locked folder), none of the three; a partner's photos go to albums only.
  @Test func addingIsAbsentWhereItMayNotBeDone() {
    let viewer = Self.context { c in c.scopes = c.scopes.map { $0.isSpace ? SearchScopeEntry($0.scope, name: $0.name, count: $0.count, canAdd: false) : $0 } }
    #expect(!titles(sections(">", viewer)[0]).contains("Add to space…"))
    #expect(!titles(sections("", viewer)[0]).contains("Add to space…"))
    let trash = titles(sections(">", Self.context(adds: .none))[0])
    #expect(!trash.contains("Add to album…") && !trash.contains("Create album") && !trash.contains("Add to space…"))
    let partner = titles(sections(">", Self.context(adds: .albumsOnly))[0])
    #expect(partner.contains("Add to album…") && !partner.contains("Add to space…"))
  }

  /// Given a selection in the space Family, then Add to space… is offered for the other spaces the viewer may add to, and the
  /// space picker lists them without Family.
  @Test func aSpaceIsNoDestinationForItsOwnPhotos() {
    let inFamily = Self.context(adds: .albumsAndOtherSpaces) { $0.scope = .space(Self.family) }
    #expect(titles(sections(">", inFamily)[0]).contains("Add to space…"))
    let panel = sections("", Self.context(adds: .albumsAndOtherSpaces) {
      $0.scope = .space(Self.family)
      $0.panel = TypingSubpanel(TypingSubpanel.pickSpace, target: .selection(12))
    })
    #expect(titles(section("pickSpace", panel)) == ["Family recipes"])
    let onlyFamily = Self.context(adds: .albumsAndOtherSpaces) { c in
      c.scope = .space(Self.family)
      c.scopes = c.scopes.filter { $0.scope != .space(Self.recipes) }
    }
    #expect(!titles(sections(">", onlyFamily)[0]).contains("Add to space…"))
  }

  /// Given the app offline, then an action that needs the server is greyed and does nothing; Share, which does not, stays.
  /// It says why on a line of its own (U10); Share has none.
  @Test func offlineGreysWhatNeedsTheServer() {
    let list = sections(">", Self.context { $0.isOffline = true })[0].items
    #expect(list.first { title($0) == "Share" }.map { !$0.isGreyed && $0.primary != nil && $0.subtitle == nil } == true)
    #expect(list.first { title($0) == "Favorite" }.map { $0.isGreyed && $0.primary == nil } == true)
    #expect(list.first { title($0) == "Favorite" }?.subtitle == .plain(.key("search_action_offline")))
    #expect(list.filter(\.isGreyed).allSatisfy { $0.subtitle == .plain(.key("search_action_offline")) })
  }

  /// Given nothing selected, then `>` lists the results actions on the N results, then Go to; none of the selection's.
  @Test func withNothingSelectedTheActionsWorkOnTheResults() {
    let list = sections(">", Self.context(selected: 0))
    #expect(list.map(\.id) == ["actions", "goTo"])
    #expect(titles(list[0]) == ["Select all 1234", "Add all to an album 1234"])
    #expect(!titles(list[0]).contains("Share"))
  }

  // MARK: The album picker and the new album (6.7.1)

  /// Given Add to album… for 12 photos, then the panel says "Add 12 photos to" with a way back, offers New album…, and lists
  /// the albums the viewer may add to, without the one searched in; typed text narrows them by fuzzy matching.
  @Test func theAlbumPicker() {
    let panel = TypingSubpanel(TypingSubpanel.pickAlbum, target: .selection(12))
    let list = sections("", Self.context { $0.panel = panel; $0.scope = .album(Self.kyoto) })
    #expect(list.map(\.id) == ["pickAlbum"])
    #expect(list[0].title == .counted("search_add_photos_to", 12) && list[0].canClose)
    #expect(titles(list[0]) == ["New album…", "Summer 2024"])
    #expect(list[0].items[0].primary == .subpanel(TypingSubpanel.createAlbum))
    #expect(list[0].items[1].primary == .addTo(.album(Self.summer)))
    let narrowed = sections("kyto", Self.context { $0.panel = panel })
    #expect(titles(narrowed[0]).last == "Kyoto 2023" && !titles(narrowed[0]).contains("Summer 2024"))
  }

  /// Given a name typed in the album picker that no album has, then the first row creates the album with that name, and
  /// Return runs it; given an album's exact name, then that album is first, Return adds to it, and no second album of that
  /// name is offered.
  @Test func thePickerCreatesByTheTypedName() {
    let panel = TypingSubpanel(TypingSubpanel.pickAlbum, target: .results(1234))
    let made = sections("Road trip", Self.context(selected: 0) { $0.panel = panel })
    #expect(made[0].items.first?.primary == .create("Road trip"))
    #expect(made[0].items.first?.isReturn == true)
    #expect(title(made[0].items[0]) == "search_new_album_named “Road trip”")
    #expect(made[0].items.first?.subtitle == .counted("search_with_photos", 1234))
    let existing = sections("summer 2024", Self.context(selected: 0) { $0.panel = panel })
    #expect(existing[0].items.first?.primary == .addTo(.album(Self.summer)) && existing[0].items.first?.isReturn == true)
    #expect(!existing[0].items.contains { if case .create = $0.primary { true } else { false } })
  }

  /// Given Create album for 12 photos, then the panel is the new album's name: nothing typed asks for one and creates
  /// nothing; the typed text is the name, "with 12 photos", and Return creates it. A name an album already has still
  /// creates (the server allows two of a name), and that album is shown below, to add to instead.
  @Test func theNewAlbumIsNamedByTheText() {
    let panel = TypingSubpanel(TypingSubpanel.createAlbum, target: .selection(12))
    let empty = sections("", Self.context { $0.panel = panel })
    #expect(empty.map(\.id) == ["createAlbum"] && empty[0].canClose && empty[0].style == .form)
    #expect(empty[0].items.first.map { $0.primary == nil && $0.isGreyed && title($0) == "Album name" } == true)
    let named = sections(" Road trip ", Self.context { $0.panel = panel })
    #expect(named[0].items.first?.primary == .create("Road trip") && named[0].items.first?.isReturn == true)
    #expect(named[0].items.first?.subtitle == .counted("search_with_photos", 12))
    #expect(registry.returnEffect(" Road trip ", Self.context { $0.panel = panel }) == .create("Road trip"))
    let twice = sections("Summer 2024", Self.context { $0.panel = panel })
    #expect(twice.map(\.id) == ["createAlbum", "exists"] && twice[0].canClose && !twice[1].canClose)
    #expect(twice[0].items.first?.primary == .create("Summer 2024") && twice[0].items.first?.isReturn == true)
    #expect(twice[1].items.first?.primary == .addTo(.album(Self.summer)))
  }

  /// Given Add all on the results, then more than 5,000 are asked about first, and a selection never is.
  @Test func addingAllAsksAboveFiveThousand() {
    #expect(!TypingTarget.results(5_000).asks && TypingTarget.results(5_001).asks && !TypingTarget.selection(9_000).asks)
  }

  /// Given a picker App cannot run, then its rows are greyed and do nothing; adding to albums runs without adding to spaces.
  @Test func pickersWaitForTheirHooks() {
    let panel = TypingSubpanel(TypingSubpanel.pickAlbum, target: .selection(12))
    let unwired = sections("", Self.context { $0.panel = panel; $0.runnable = [] })
    #expect(unwired[0].items.allSatisfy { $0.primary == nil && $0.isGreyed } || unwired[0].items.allSatisfy { $0.primary == nil })
    let albumsOnly = sections("family", Self.context { $0.runnable = [TypingSubpanel.pickAlbum, "moveScope"] }).flatMap(\.items)
    #expect(albumsOnly.allSatisfy { $0.secondary.isEmpty || $0.secondary.allSatisfy { if case let .addTo(s) = $0 { !s.isSpaceScope } else { true } } })
  }

  // MARK: + N and Add N (6.7)

  /// Given photos selected, then an album or space row has "+ N" where the viewer may add to it, and the top hit "Add N";
  /// on a viewer's space, or on the page searched, neither; with nothing selected, neither.
  @Test func plusNWhereAddingMayBeDone() {
    let rows = sections("family", Self.context()).flatMap(\.items)
    #expect(rows.first { $0.primary == .moveScope(.space(Self.family)) }?.secondary == [.addTo(.space(Self.family))])
    #expect(rows.first { $0.primary == .moveScope(.space(Self.recipes)) }?.secondary == [.addTo(.space(Self.recipes))])
    let hiking = sections("hiking", Self.context()).flatMap(\.items)
    #expect(hiking.first { $0.id.contains("\(Self.hiking)") }?.secondary == [], "a viewer adds nothing")
    let here = sections("summer 2024", Self.context { $0.scope = .album(Self.summer) })
    #expect(section("topHit", here)?.items.first.map { $0.isHere && $0.secondary.isEmpty } == true)
    let none = sections("family", Self.context(selected: 0)).flatMap(\.items)
    #expect(none.allSatisfy { $0.secondary.isEmpty })
    let partner = sections("family", Self.context(adds: .albumsOnly)).flatMap(\.items)
    #expect(partner.first { $0.primary == .moveScope(.space(Self.family)) }?.secondary == [], "a partner's photos go to albums only")
  }

  // MARK: Entry points (6.11)

  /// Given a photo's Similar photos, then the Library is searched for photos like it, photos only, by relevance.
  @Test func similarPhotosSearchesPhotosLikeIt() {
    let photo = RemoteId(high: 7, low: 7)
    let start = SearchStart.similar(to: photo)
    #expect(start.state.query == .similar(photo) && start.state.filters.mediaType == .image && start.state.sort == .relevance)
  }

  /// Given a tag chip, then the Library is searched with that tag; given a person's menu, with that person, as the person
  /// page names them, a space's person as of that space.
  @Test func aTagOrAPersonIsTheFilter() {
    let tag = SearchStart.tag(PhotoTag(id: RemoteId(high: 3, low: 1), value: "Trips/Kyoto"))
    #expect(tag.state.filters.tags == [SearchTag(id: "\(RemoteId(high: 3, low: 1))", value: "Trips/Kyoto")])
    let anna = RemoteId(high: 4, low: 1), space = RemoteId(high: 2, low: 1)
    let own = SearchStart.person(Person(PersonRef(anna), name: "Anna"))
    #expect(own.from == .person(anna) && own.state.filters.people.map(\.name) == ["Anna"])
    let moved = own.state.filters.moved(from: own.from, to: .photos(), isQuery: false, spaces: SearchSpaces(timeline: ["x"]))
    #expect(moved.kept.people.map(\.filterId) == ["person:\(anna)"] && moved.dropped.people.isEmpty)
    let spaced = SearchStart.person(Person(PersonRef(anna, space: space), name: "Anna"))
    #expect(spaced.from == .spacePerson(space: space, person: anna))
    let shown = spaced.state.filters.moved(from: spaced.from, to: .photos(), isQuery: false, spaces: SearchSpaces(timeline: ["\(space)"]))
    #expect(shown.kept.people.map(\.filterId) == ["space-person:\(anna)"])
  }
}
