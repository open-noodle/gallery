import Foundation
import Testing
@testable import CoreModel

/// List search: on the Albums, Spaces, People and Places lists the field filters the list by fuzzy matching
///, in the list's own order, and "@" offers the people whose tokens narrow it.
struct ListSearchTests {
  private struct Item: Equatable {
    let name: String
    var other = ""
  }

  private func kept(_ names: [String], _ typed: String) -> [String] {
    ListMatch.kept(names.map { Item(name: $0) }, typed) { [$0.name] }.map(\.name)
  }

  /// Given a list in its sort, when a text is typed, then what matches stays in that order: matching never re-sorts by score.
  @Test func theListKeepsItsOwnOrder() {
    let sorted = ["Lisbon 2023", "Summer 2024", "Summer in Portugal", "Sumo"]
    #expect(kept(sorted, "summer") == ["Summer 2024", "Summer in Portugal"])
    #expect(kept(["Summer in Portugal", "Summer 2024"], "summer") == ["Summer in Portugal", "Summer 2024"], "not best first")
  }

  /// Given nothing typed, or only spaces, then every item is kept, in order.
  @Test func nothingTypedKeepsEverything() {
    #expect(kept(["b", "a", "c"], "") == ["b", "a", "c"])
    #expect(kept(["b", "a", "c"], "   ") == ["b", "a", "c"])
  }

  /// Given the matching rules, then words in any order, a year's ending, one typo and diacritics all find the name.
  @Test(arguments: [
    ("2024 summer", "Summer 2024"), ("24", "Summer 2024"), ("sumer", "Summer 2024"), ("lisbn", "Lisbon"), ("zurich", "Zürich"),
    ("SAO PAULO", "São Paulo"), ("emile", "Émile"),
  ])
  func fuzzyRulesFindTheName(typed: String, name: String) {
    #expect(kept([name, "Other"], typed) == [name], "\(typed) → \(name)")
  }

  /// Given a number with a typo, or two typos, then nothing is found: a typo is never forgiven in a number.
  @Test func aNumberIsNeverGuessed() {
    #expect(kept(["Summer 2023"], "2022").isEmpty)
    #expect(kept(["Lisbon"], "lxsbxn").isEmpty)
  }

  /// Given items with several names (an album's name and its description, a city and its country), then any one of them may
  /// match, but every typed word must match within that one.
  @Test func anyOfTheNamesMatches() {
    let items = [Item(name: "Dolomites", other: "Three days from hut to hut"), Item(name: "Kyoto", other: "Japan")]
    #expect(ListMatch.kept(items, "hut") { [$0.name, $0.other] }.map(\.name) == ["Dolomites"])
    #expect(ListMatch.kept(items, "japan") { [$0.name, $0.other] }.map(\.name) == ["Kyoto"])
    #expect(ListMatch.kept(items, "kyoto japan") { [$0.name, $0.other] }.isEmpty, "one name holds all the words")
  }

  /// Given an item with no name (an unnamed person), then it is kept while nothing is typed and never matches a text.
  @Test func anItemWithoutANameMatchesNoText() {
    let items = [Item(name: "Anna"), Item(name: "")]
    #expect(ListMatch.kept(items, "") { $0.name.isEmpty ? [] : [$0.name] }.count == 2)
    #expect(ListMatch.kept(items, "an") { $0.name.isEmpty ? [] : [$0.name] }.map(\.name) == ["Anna"])
  }

  // MARK: the query

  /// Given "@" first, then the rest names people to pick and the list is not matched by it; otherwise the text is the list's.
  @Test func anAtNamesPeopleNotTheList() {
    #expect(ListQuery(text: "@an").people == "an" && ListQuery(text: "@an").words == "")
    #expect(ListQuery(text: "@").people == "")
    #expect(ListQuery(text: "an").people == nil && ListQuery(text: "an").words == "an")
    #expect(ListQuery(text: " a@b").people == nil)
  }

  /// Given a person picked from "@", then a token is added once, the "@…" text goes, and removing it takes it away again.
  @Test func pickingAPersonAddsATokenOnce() {
    var q = ListQuery(text: "@an")
    q.add(ListPerson(id: "1", name: "Anna", count: 3))
    #expect(q.text == "" && q.tokens == [ListToken(id: "1", name: "Anna")])
    q.text = "@an"
    q.add(ListPerson(id: "1", name: "Anna", count: 3))
    #expect(q.tokens.count == 1, "never twice")
    q.remove("1")
    #expect(q.tokens.isEmpty && q.isEmpty)
    #expect(!ListQuery(text: "x").isEmpty && !ListQuery(tokens: [ListToken(id: "1", name: "A")]).isEmpty && ListQuery(text: "  ").isEmpty)
  }

  // MARK: "@" people

  /// Given the people of a list, then "@" lists those not chosen yet whose name matches, best match first, then those with
  /// more items; "@" alone lists them all, the most items first.
  @Test func atListsThePeopleNotChosenYet() {
    let people = [
      ListPerson(id: "1", name: "Annabel", count: 9), ListPerson(id: "2", name: "Anna", count: 2), ListPerson(id: "3", name: "Ben", count: 5),
    ]
    #expect(ListMatch.people(people, ListQuery(text: "@")).map(\.name) == ["Annabel", "Ben", "Anna"])
    #expect(ListMatch.people(people, ListQuery(text: "@ann")).map(\.name) == ["Annabel", "Anna"], "as good a match: more items first")
    #expect(ListMatch.people(people, ListQuery(text: "@anna")).map(\.name) == ["Anna", "Annabel"], "the whole name first")
    #expect(ListMatch.people(people, ListQuery(text: "@", tokens: [ListToken(id: "3", name: "Ben")])).map(\.name) == ["Annabel", "Anna"])
    #expect(ListMatch.people(people, ListQuery(text: "ann")).isEmpty, "only after @")
  }

  /// Given who each item belongs to, then each person comes once, counted over the items, by name.
  @Test func peopleAreCountedOverTheList() {
    let items: [[ListToken]] = [
      [ListToken(id: "1", name: "Anna")], [ListToken(id: "1", name: "Anna"), ListToken(id: "2", name: "Ben")], [],
    ]
    #expect(ListMatch.people(items) { $0 } == [ListPerson(id: "1", name: "Anna", count: 2), ListPerson(id: "2", name: "Ben", count: 1)])
  }

  /// Given "@" typed on a list with people, then one People section of typing's rows, each adding that person's token
  /// and saying how many items are theirs; nothing without "@", or with nobody left to pick.
  @Test func atShowsPeopleAsTypingRows() {
    let people = [ListPerson(id: "1", name: "Anna", count: 2)]
    let sections = ListMatch.sections(people, ListQuery(text: "@a"), counted: "albums_count")
    #expect(sections.count == 1 && sections.first?.title == .plain(.key("people")))
    #expect(sections.first?.items.map(\.primary) == [.addFilter(.people, WidgetOption(id: "1", label: .verbatim("Anna"), count: 2))])
    #expect(sections.first?.items.first?.subtitle == .counted("albums_count", 2))
    #expect(ListMatch.sections(people, ListQuery(text: "a"), counted: "albums_count").isEmpty)
    #expect(ListMatch.sections(people, ListQuery(text: "@", tokens: [ListToken(id: "1", name: "Anna")]), counted: "albums_count").isEmpty)
  }

  // MARK: people and places

  /// Given people, then names are matched fuzzily, unnamed people only while nothing is typed, in the page's order.
  @Test func peopleByName() {
    let people = ["Zoë", "", "Łukasz", "Anna"].enumerated().map { Person(PersonRef(RemoteId(high: 1, low: UInt64($0.offset + 1))), name: $0.element) }
    #expect(peopleMatching(people, "").count == 4)
    #expect(peopleMatching(people, "zoe").map(\.name) == ["Zoë"])
    #expect(peopleMatching(people, "lukas").map(\.name) == ["Łukasz"])
    #expect(peopleMatching(people, "ana").map(\.name) == ["Anna"], "one typo")
    #expect(peopleMatching(people, "x").isEmpty)
  }

  /// Given places, then a city is found by its own name or by its country's, in the list's order.
  @Test func placesByCityOrCountry() {
    let cover = RemoteId(high: 1, low: 1)
    let all = [
      Place(city: "Kyoto", cover: cover, country: "Japan"), Place(city: "Lisbon", cover: cover, country: "Portugal"),
      Place(city: "Porto", cover: cover, country: "Portugal"), Place(city: "Zürich", cover: cover),
    ]
    #expect(placesMatching(all, "portugal").map(\.city) == ["Lisbon", "Porto"])
    #expect(placesMatching(all, "kyto").map(\.city) == ["Kyoto"])
    #expect(placesMatching(all, "zurich").map(\.city) == ["Zürich"])
    #expect(placesMatching(all, "").count == 4)
    let abroad = [Place(city: "Berlin", cover: cover, country: "Germany"), Place(city: "Kyoto", cover: cover, country: "Japan")]
    let hungarian = Locale(identifier: "hu")
    #expect(placesMatching(abroad, "németország", locale: hungarian).map(\.city) == ["Berlin"], "as the reader calls it")
    #expect(placesMatching(abroad, "germany", locale: hungarian).map(\.city) == ["Berlin"], "and as it is stored")
    #expect(placesMatching(abroad, "németország").isEmpty)
  }

  /// Given the map's photos, then a city, a country or a near miss names the places to show, and a word that is no place names
  /// none; with nothing typed every photo stays, those without a place too.
  @Test func theMapsPhotosByCityOrCountry() {
    func marker(_ n: Int64, _ city: String?, _ country: String?) -> MapMarker {
      MapMarker(row: RowKey(low: n), asset: RemoteId(high: 1, low: UInt64(n)), latitude: 1, longitude: 1, city: city, country: country)
    }
    let all = [marker(1, "Kyoto", "Japan"), marker(2, "Lisbon", "Portugal"), marker(3, nil, "Portugal"), marker(4, "Porto", "Portugal"),
               marker(5, nil, nil)]
    func found(_ typed: String) -> [Int64] { markersIn(all, mapPlacesMatching(all, typed)).map(\.row.low) }
    #expect(mapPlacesMatching(all, "portugal") == ["Portugal"])
    #expect(found("portugal") == [2, 3, 4])
    #expect(found("lisbn") == [2])
    #expect(mapPlacesMatching(all, "dog") == [] && found("dog").isEmpty)
    #expect(mapPlacesMatching(all, " ") == nil && found("").count == 5)
    let abroad = [marker(1, "Berlin", "Germany"), marker(2, "Turkey", "United States")], hungarian = Locale(identifier: "hu")
    #expect(mapPlacesMatching(abroad, "németország", locale: hungarian) == ["Germany"], "by the reader's name, told by the stored one")
    #expect(mapPlacesMatching(abroad, "germany", locale: hungarian) == ["Germany"])
    #expect(mapPlacesMatching(abroad, "törökország", locale: hungarian) == [], "a city is no country of the same name")
  }
}
