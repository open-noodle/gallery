import CoreAPI
import CoreHTTP
import CoreModel
import CoreREST
@testable import FeatureSearch
import Foundation
import Testing
@testable import UITimeline

/// The quick filters and their pickers through every seam below the screen (search spec 6.4, 6.5, slice 21d), against the
/// recorded server: the session's options model over the real REST calls, the pickers' sheet models choosing as a tap would,
/// the quick bar, and the results' source. Anna is chosen in People, 2024 in When, and Kyoto found in Places by a typo; after
/// each choice the options are asked for again, availability first and each list on its own, and every request is one the real
/// server answered. At the end the results and the counts beside them agree.
@MainActor
@Suite(.timeLimit(.minutes(2)))
struct SearchPickerFlowTests {
  static let set = SearchFlowContractTests.set
  static let lists = ["availability", "total", "time", "people", "tags", "places", "cameras", "ratings", "mediaTypes"]

  static func names(_ prefix: String) -> [String] { lists.map { "\(prefix)-\($0)" } }

  @Test func peopleWhenAndPlacesChosenInTheirPickers() async throws {
    let me = Self.set.id("user:me")
    let device = try await Device(user: me)
    defer { Task { await device.close() } }
    let steps = ["dimension-photos", "mode-photos-anna", "mode-photos-anna-2024", "mode-photos-anna-2024-kyoto"]
    let timeline = ["mode-photos-anna-2024-kyoto-timeline-buckets", "mode-photos-anna-2024-kyoto-timeline-bucket-2024-06-01"]
    let server = ContractServer(Self.set.named(steps.flatMap(Self.names) + timeline))
    let calls = SearchCalls(ApiCaller(server))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: ServerRows())
    ports.zone = { device.zone }
    let clock = SearchFlowContractTests.clock, newest = SearchFlowContractTests.newest
    let model = SearchOptionsModel(ports)
    var state = SearchState()
    func load(_ step: String) async {
      model.load(.photos(), state, on: newest, clock: clock, warmed: nil)
      await model.settled()
      #expect(Set(Self.names(step)).isSubset(of: Set(server.served)), "\(step): availability and every list asked for")
      #expect(server.unmatched == [], "\(step): nothing the server would not answer")
    }
    func bar() -> SearchQuickBar {
      SearchQuickBar(SearchWidget.defaultQuick, state: state, scope: .photos(), server: newest, options: model.options, wholeScope: model.whole.value)
    }

    // Search opens: the three quick filters, all there to tap, none on.
    await load("dimension-photos")
    #expect(bar().filters.map(\.id) == [.people, .when, .places] && bar().filters.allSatisfy { $0.isEnabled && !$0.isActive })
    #expect(model.whole.value?.hasPeople == true)

    // People: Anna, as her face is tapped in the picker.
    let people = PeopleSheet(model.options.lists.people, filters: state.filters, fixed: nil, recentIds: [], prefs: SearchSheetPrefs(), typed: "ana")
    let anna = try #require(people.matches.first, "\"ana\" finds Anna by one typo")
    #expect(anna.person.name == "Anna" && anna.count != nil)
    let widget = SearchWidgetID.people.descriptor
    widget.select(WidgetOption(id: anna.person.filterId, label: .verbatim(anna.person.name), face: anna.person.profile), in: &state.filters)
    await load("mode-photos-anna")
    #expect(model.options.lists.people?.contains { $0.person.filterId == anna.person.filterId } == true)

    // When: the year 2024 among the years the photos with Anna have.
    let years = WhenSheet(model.options.lists.months).years
    #expect(years.contains { $0.year == 2024 })
    state.filters.date = WhenSheet.toggled(.year(2024), state.filters.date)
    await load("mode-photos-anna-2024")

    // Places: "kyto" opens Japan at Kyoto.
    let places = PlacesSheet(model.options.lists.countries, place: nil, open: [], sort: .count, typed: "kyto")
    let japan = try #require(places.rows.first)
    #expect(places.rows.count == 1 && japan.country.name == "Japan" && japan.isOpen && japan.cities.map(\.name) == ["Kyoto"])
    state.filters.place = PlacesSheet.toggled(SearchPlace(country: "Japan", city: "Kyoto"), state.filters.place)
    await load("mode-photos-anna-2024-kyoto")

    // The bar shows all three on, the Filters button has nothing else to count.
    #expect(bar().filters.map(\.isActive) == [true, true, true] && bar().elsewhere == 0)

    // The results and the count beside them agree.
    let total = try #require(model.options.lists.total)
    let source = SearchTimeline(SearchPlan(.photos(), state, on: newest, clock: clock), beside: .main(.both), ports)
    let seen = await states(of: source) { $0.count == total }
    #expect(seen.last?.count == total && source.answer.value.total == total)
    #expect(server.unmatched == [])
  }
}
