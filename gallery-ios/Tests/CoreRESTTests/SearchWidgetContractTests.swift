import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// The widget catalogue end to end over the recorded traffic (search spec 6.15): the Library's lists come from their
/// recordings, values are chosen in the widgets as a screen would choose them, and the requests that follow are the recorded
/// requests of the walk that set the same filters by hand.
struct SearchWidgetContractTests {
  let contracts = SearchContractTests()

  /// The unfiltered Library's lists, each read from its own recording.
  func library(_ dimensions: [SearchDimension]) async throws -> SearchOptions {
    var options = SearchOptions()
    let params = SearchPlan(.photos(), SearchState(), on: SearchContractTests.newest, clock: SearchContractTests.clock).params
    for dimension in dimensions {
      let server = ContractServer([SearchContractTests.set["dimension-photos-\(dimension.rawValue)"]])
      options.merge(try await SearchCalls(server.caller).options(params, [dimension]))
      #expect(server.served.count == 1 && server.unmatched == [], "\(dimension)")
    }
    return options
  }

  /// Taps the option that reads `label` in the widget.
  func choose(_ id: SearchWidgetID, _ label: WidgetText, _ options: SearchOptions, _ state: inout SearchState) throws {
    let widget = id.descriptor
    let option = try #require(widget.options(options)?.first { $0.label == label }, "\(id) has no \(label)")
    widget.select(option, in: &state.filters)
  }

  /// Every recording of the hand-made walk, sent from the state the widgets made; and the same request as by hand.
  func replays(_ prefix: String, _ state: SearchState) async throws {
    let flow = try #require(SearchContractTests.flows.first { $0.prefix == prefix })
    let plan = SearchPlan(flow.scope, state, on: flow.server, clock: SearchContractTests.clock)
    #expect(plan == flow.plan, "\(prefix)")
    let names = SearchContractTests.names(of: prefix)
    #expect(names.count >= 9, "\(prefix)")
    for name in names { _ = try await contracts.replay(name, String(name.dropFirst(prefix.count + 1)), plan) }
  }

  @Test func peopleWhenAndPlacesChosenInTheirWidgets() async throws {
    let options = try await library([.people, .time, .places])
    var state = SearchState()
    try choose(.people, .verbatim("Anna"), options, &state)
    try choose(.when, .date(.year(2024)), options, &state)
    try choose(.places, .verbatim("Kyoto"), options, &state)
    #expect(state.activeWidgets(in: .photos()) == [.people, .when, .places])
    // The face is the server's: what the token and the quick filter draw.
    #expect(SearchWidgetID.people.descriptor.activeFace(state.filters)?.kind == .person)
    try await replays("mode-photos-anna-2024-kyoto", state)
  }

  @Test func favoritesStarsAndACameraChosenInTheirWidgets() async throws {
    let options = try await library([.cameras, .ratings])
    var state = SearchState()
    try choose(.favorites, .key("favorites"), options, &state)
    try choose(.rating, .stars(3), options, &state)
    try choose(.camera, .verbatim("iPhone 15"), options, &state)
    #expect(state.filters.camera == SearchCamera(make: "Apple", model: "iPhone 15"))
    try await replays("mode-filters-favorites-rating-camera", state)
  }
}
