import CoreModel
@testable import FeatureSearch
import GalleryStrings
import Testing

/// Typing's model and words: what a row does to the session, the recents it keeps, the effects only
/// App can run greyed until App wires them, and every title in English.
@MainActor
struct TypingModelTests {
  let en = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

  /// Given every section the standard sources draw and every standard action, then each reads in English, never as a key.
  @Test func everyTitleReadsInEnglish() {
    var c = TypingContext(scope: .photos(), words: .plain)
    c.total = 1234
    c.selected = 0
    let titles = TypingAction.standard.map { SearchWords.typing($0.title(c), en) }
    #expect(titles.contains("Select all 1,234") && titles.contains("Settings") && titles.contains("Add all 1,234 to an album…"))
    var sections = TypingRegistry.standard.sources.compactMap { $0.title(c) }.map { SearchWords.typing($0, en) }
    sections += TypingRegistry.standard.prefixes.map { SearchWords.key($0.label, en) }
    sections += [SearchWords.typing(.counted("selected_count", 12), en), SearchWords.typing(.counted("search_kind_space", 2), en)]
    for title in titles + sections { #expect(!title.contains("_"), "\(title)") }
    #expect(sections.contains("Top hit") && sections.contains("Albums & spaces") && sections.contains("Recently opened"))
    #expect(sections.contains("12 selected") && sections.contains("Space · 2 photos"))
    #expect(SearchWords.typing(.looksLike("dogs"), en) == "Photos that look like “dogs”")
    // The pickers' words (6.7.1).
    #expect(SearchWords.typing(.counted("search_add_photos_to", 12), en) == "Add 12 photos to")
    #expect(SearchWords.typing(.named("search_new_album_named", "Road trip"), en) == "New album “Road trip”")
    #expect(SearchWords.typing(.counted("search_with_photos", 1), en) == "with 1 photo")
    let picks = TypingAction.selection([]).map { SearchWords.typing($0.title(c), en) }
    #expect(picks == ["Add to album…", "Create album", "Add to space…"])
    #expect(SearchWords.typing(.joined([.verbatim("Anna"), .key("favorites")]), en) == "Anna · Favorites")
  }

  /// Given "kyo" typed and not run, when the keyboard is hidden, then the text goes with it, so the field never shows words
  /// the results do not follow, and the filters stay (hiding the keyboard keeps the tokens).
  @Test func hidingTheKeyboardTakesTheTextNotTheTokens() {
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    session.state.filters.favoritesOnly = true
    let typing = TypingModel()
    typing.change = { edit in edit(&session) }
    typing.opened()
    typing.text = "kyo"
    typing.closed()
    #expect(typing.text == "")
    #expect(session.state.filters.favoritesOnly && session.state.query == .none, "the filters stay and nothing ran")
  }

  /// Given "kyo" typed, when the photos are scrolled, then the text stays, to go on from.
  @Test func scrollingThePhotosKeepsTheText() {
    let typing = TypingModel()
    typing.opened()
    typing.text = "kyo"
    typing.closed(keepsText: true)
    #expect(typing.text == "kyo")
    typing.opened()
    #expect(typing.text == "kyo")
    typing.closed()
    #expect(typing.text == "", "hidden by its button, the text goes as before")
  }

  /// Given the field opened and closed again and again, then the albums and spaces typing moves to are followed while it is
  /// open, once, and let go when it closes (each opening once left both lists followed for ever, and every
  /// leftover read each album and space again at every change, slowing every page opened after it).
  @Test func theListsAreFollowedOnlyWhileTypingIsOpen() async throws {
    final class Readers {
      var now = 0
      var most = 0
    }
    let readers = Readers()
    let typing = TypingModel()
    typing.readScopes = { @MainActor in
      readers.now += 1
      readers.most = max(readers.most, readers.now)
      try? await Task.sleep(for: .seconds(3600))
      readers.now -= 1
    }
    for _ in 0..<3 {
      typing.opened()
      typing.opened()
      try await Task.sleep(for: .milliseconds(50))
      #expect(readers.now == 1, "followed while open")
      typing.closed()
      let end = ContinuousClock.now + .seconds(5)
      while readers.now > 0, ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
      #expect(readers.now == 0, "let go when it closes")
    }
    #expect(readers.most == 1, "never two at once")
  }

  /// Given a row tapped, then a filter changes the session and empties the field; More actions types ">"; a move or an
  /// action goes to App's hook, and none is greyed only while App has one.
  @Test func rowsChangeTheSessionOrAskApp() {
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    let typing = TypingModel()
    typing.change = { $0(&session) }
    typing.text = "fav"
    typing.perform(.addFilter(.favorites, WidgetOption(id: "on", label: .key("favorites"))))
    #expect(session.state.filters.favoritesOnly && typing.text == "")
    typing.perform(.type(">"))
    #expect(typing.text == ">")
    var moved: SearchScope?
    #expect(!typing.context(session, options: SearchOptions(), server: nil).canRun(.moveScope(.favorites)))
    typing.moveScope = { moved = $0 }
    typing.perform(.moveScope(.album(RemoteId(high: 1, low: 1))))
    #expect(moved == .album(RemoteId(high: 1, low: 1)))
    #expect(typing.context(session, options: SearchOptions(), server: nil).canRun(.moveScope(.favorites)))
    #expect(!typing.context(session, options: SearchOptions(), server: nil).canRun(.action("selectAll")))
  }

  /// Given the search moved from the Library into an album, then the context names the way back; "Back to …" asks App's hook,
  /// and is greyed until App has one.
  @Test func backToAsksApp() {
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    session.move(to: .album(RemoteId(high: 1, low: 1)), place: "photos", depth: 1, spaces: SearchSpaces())
    let typing = TypingModel()
    let before = typing.context(session, options: SearchOptions(), server: nil, backName: "Library")
    #expect(before.back == .photos() && before.backName == "Library" && !before.canRun(.back))
    var asked = 0
    typing.back = { asked += 1 }
    #expect(typing.context(session, options: SearchOptions(), server: nil).canRun(.back))
    typing.perform(.back)
    #expect(asked == 1)
  }

  /// Given a recent with Anna and a space's Pia, when it is tapped in the Family space, then it is translated as a move would
  /// be: Pia by her bare id, Anna dropped and said to be.
  @Test func aRecentIsTranslatedToTheScope() {
    let family = RemoteId(high: 2, low: 1)
    var session = SearchSession(place: "spaces", depth: 1, scope: .space(family))
    let typing = TypingModel()
    typing.change = { $0(&session) }
    var said: [(SearchFilters, SearchScope)] = []
    typing.dropped = { said.append(($0, $1)) }
    var recent = SearchState()
    recent.filters.toggle(SearchPerson(filterId: "person:anna", name: "Anna", profile: PersonProfile(id: "anna", kind: .person)))
    recent.filters.toggle(
      SearchPerson(filterId: "space-person:pia", name: "Pia", profile: PersonProfile(id: "pia", kind: .spacePerson, space: "\(family)")))
    recent.filters.minRating = 3
    typing.perform(.recall(SearchRecent(recent)))
    #expect(session.state.filters.people.map(\.filterId) == ["pia"] && session.state.filters.minRating == 3)
    #expect(said.count == 1 && said.first?.0.people.map(\.name) == ["Anna"] && said.first?.1 == .space(family))
  }

  /// Given a search that ends, then it is kept once; the same session changing on its page keeps nothing, and the field
  /// empties when the search ends.
  @Test func recentsAreKeptWhenTheSearchEnds() {
    let typing = TypingModel()
    var kept: [SearchRecents] = []
    typing.keep = { kept.append($0) }
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    session.state.submit("dogs")
    typing.follow(from: nil, to: session)
    var changed = session
    changed.state.filters.favoritesOnly = true
    typing.follow(from: session, to: changed)
    #expect(kept.isEmpty)
    typing.text = "ca"
    typing.follow(from: changed, to: nil)
    #expect(kept.count == 1 && kept[0].searches.first == SearchRecent(changed.state) && typing.text == "")
    typing.clearRecents()
    #expect(kept.last?.searches.isEmpty == true && typing.recents.searches.isEmpty)
  }
}
