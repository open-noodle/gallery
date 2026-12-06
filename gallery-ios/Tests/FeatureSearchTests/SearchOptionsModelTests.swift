import CoreAPI
import CoreModel
@testable import FeatureSearch
import Foundation
import Synchronization
import Testing

/// A server whose options name the city they were asked for, each list after its own wait, and that writes down every request.
final class ScriptedOptions: SearchOptionCalls {
  let server: SearchServer
  /// Per city asked for ("-" for none), how long each answer takes.
  let waits: [String: Duration]
  let asked = Mutex<[String]>([])
  let stale = Mutex(0)

  init(_ server: SearchServer = gallery, waits: [String: Duration] = [:]) {
    self.server = server
    self.waits = waits
  }

  func capabilities() async throws -> SearchServer { server }

  func options(_ p: SearchParams, _ dimensions: Set<SearchDimension>) async throws -> SearchOptionsPart {
    let city = p.city ?? "-"
    asked.withLock { $0.append("\(city) \(dimensions.first?.rawValue ?? "availability")") }
    try? await Task.sleep(for: waits[city] ?? .zero)
    var part = SearchOptionsPart()
    part.stale = stale.withLock { left in
      defer { left = max(0, left - 1) }
      return left > 0
    }
    if dimensions.isEmpty {
      part.availability = SearchAvailability(
        hasAssets: true, hasPeople: true, hasTags: city == "-", hasPlaces: true, hasCameras: true, hasRatings: true,
        hasImages: true, hasVideos: true, hasFavorites: true, hasAssetsInAlbum: true, hasAssetsNotInAlbum: true)
    }
    if dimensions.contains(.people) { part.people = [SearchPersonOption(SearchPerson(filterId: "person:\(city)", name: city), count: 1)] }
    if dimensions.contains(.places) { part.countries = [SearchCountry(city, count: 2)] }
    return part
  }

  func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart {
    asked.withLock { $0.append("suggestions") }
    var part = SearchOptionsPart()
    part.countries = [SearchCountry("Japan")]
    return part
  }

  func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount] {
    asked.withLock { $0.append("cities \(country)") }
    return [SearchNamedCount("Kyoto")]
  }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct SearchOptionsModelTests {
  func model(_ options: ScriptedOptions, results: FakeResults = FakeResults()) -> SearchOptionsModel {
    SearchOptionsModel(SearchPorts(results: results, options: options, local: FakeLocal(here: [:]), rows: ServerRows()))
  }

  func state(_ city: String? = nil) -> SearchState {
    var state = SearchState()
    if let city { state.filters.place = SearchPlace(city: city) }
    return state
  }

  /// Given Gallery with options, when search opens on the Library, then availability is asked first, then every list on its
  /// own; each lands in the options, and the unfiltered answer is remembered as the whole scope's.
  @Test func availabilityFirstThenEveryList() async {
    let calls = ScriptedOptions(), options = model(calls)
    options.load(.photos(), state(), on: gallery, clock: clock, warmed: nil)
    await options.settled()
    let asked = calls.asked.withLock { $0 }
    #expect(asked.first == "- availability")
    #expect(Set(asked.dropFirst()) == Set(SearchDimension.allCases.map { "- \($0.rawValue)" }) && asked.count == 9)
    #expect(options.options.lists.people?.first?.person.name == "-" && options.options.lists.countries?.first?.name == "-")
    #expect(options.whole.value?.hasTags == true)
  }

  /// Given filters set when search opens (a restored search), then the whole scope's availability is asked for without them.
  @Test func filtersAtTheStartAskForTheWholeScopeToo() async {
    let calls = ScriptedOptions(), options = model(calls)
    options.load(.photos(), state("Kyoto"), on: gallery, clock: clock, warmed: nil)
    await options.settled()
    #expect(calls.asked.withLock { $0 }.contains("- availability"))
    #expect(options.whole.value?.hasTags == true && options.options.availability?.hasTags == false)
  }

  /// Given the answers for Kyoto are slow, when Lisbon is chosen before they land, then only Lisbon's are shown.
  @Test func anAnswerForFiltersNoLongerSetIsDropped() async throws {
    let calls = ScriptedOptions(waits: ["Kyoto": .milliseconds(300)]), options = model(calls)
    options.load(.photos(), state("Kyoto"), on: gallery, clock: clock, warmed: nil)
    try await Task.sleep(for: .milliseconds(20))
    options.load(.photos(), state("Lisbon"), on: gallery, clock: clock, warmed: nil)
    await options.settled()
    try await Task.sleep(for: .milliseconds(400))
    #expect(options.options.lists.people?.first?.person.name == "Lisbon")
    #expect(options.options.lists.countries?.first?.name == "Lisbon")
  }

  /// Given the Library's lists, when a filter is added, then the lists stay until their new answers replace them; another
  /// scope starts from its own.
  @Test func listsStayUntilReplacedWithinAScope() async {
    let calls = ScriptedOptions(waits: ["Kyoto": .milliseconds(200)]), options = model(calls)
    options.load(.photos(), state(), on: gallery, clock: clock, warmed: nil)
    await options.settled()
    options.load(.photos(), state("Kyoto"), on: gallery, clock: clock, warmed: nil)
    #expect(options.options.lists.people?.first?.person.name == "-")
    await options.settled()
    #expect(options.options.lists.people?.first?.person.name == "Kyoto")
    var warmed = SearchOptions()
    var part = SearchOptionsPart()
    part.total = 3
    warmed.merge(part)
    options.load(.favorites, state(), on: gallery, clock: clock, warmed: warmed)
    #expect(options.options.lists.people == nil && options.options.lists.total == 3)
  }

  /// A stale answer is shown, and asked for again until it is not.
  @Test func aStaleAnswerIsAskedAgain() async {
    let calls = ScriptedOptions(), options = model(calls)
    calls.stale.withLock { $0 = 1 }
    options.load(.photos(), state(), on: gallery, clock: clock, warmed: nil)
    await options.settled()
    #expect(calls.asked.withLock { $0 }.count == 18 && !options.options.isStale)
  }

  /// Given stock Immich, nothing is asked and nothing is listed; given an older Gallery, its suggestions, the months from the
  /// timeline, and a country's cities when it is opened.
  @Test func stockImmichAndOlderServers() async throws {
    let stock = ScriptedOptions(.stock), a = model(stock)
    a.load(.photos(), state(), on: .stock, clock: clock, warmed: nil)
    await a.settled()
    #expect(stock.asked.withLock { $0 } == [] && a.options == .unsupported)

    let older = SearchServer(isGallery: true, hasOptions: false, localTakenRange: true)
    let calls = ScriptedOptions(older), results = FakeResults(months: [SearchMonth(year: 2024, month: 6, count: 2)])
    let b = model(calls, results: results)
    b.load(.photos(), state(), on: older, clock: clock, warmed: nil)
    await b.settled()
    #expect(calls.asked.withLock { $0 } == ["suggestions"] && !b.options.hasCounts)
    #expect(b.options.lists.months == [SearchMonth(year: 2024, month: 6, count: 2)] && results.asked.withLock { $0.months } == 1)
    b.cities(of: "Japan", clock: clock)
    for _ in 0..<500 where b.options.lists.countries?.first?.cities == nil { try await Task.sleep(for: .milliseconds(2)) }
    #expect(b.options.lists.countries?.first?.cities == [SearchNamedCount("Kyoto")])
  }
}
