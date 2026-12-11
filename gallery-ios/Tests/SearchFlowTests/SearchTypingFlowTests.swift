import CoreAPI
import CoreHTTP
import CoreModel
import CoreREST
@testable import FeatureSearch
import Foundation
import Testing
@testable import UITimeline

/// Typing through every seam below the screen (search spec 6.7, slice 21g), against the recorded server: text typed in the
/// field, the fuzzy matcher and the registered sources building the panel's sections from the options the real REST calls
/// loaded, a tap on a Filters row and Return on an exact name changing the session's filters, and the requests `SearchCalls`
/// builds from them, each one the real server answered. "ana" finds Anna by one typo, "24" finds 2024 by its ending, and
/// "Kyoto" + Return applies the place rather than a smart search. The search, ended, is a recent that brings it all back.
@MainActor
@Suite(.timeLimit(.minutes(2)))
struct SearchTypingFlowTests {
  static let set = SearchFlowContractTests.set

  @Test func typedTextBecomesFiltersAndRequests() async throws {
    let device = try await Device(user: Self.set.id("user:me"))
    defer { Task { await device.close() } }
    let steps = ["dimension-photos", "mode-photos-anna", "mode-photos-anna-2024", "mode-photos-anna-2024-kyoto"]
    let timeline = ["mode-photos-anna-2024-kyoto-timeline-buckets", "mode-photos-anna-2024-kyoto-timeline-bucket-2024-06-01"]
    let server = ContractServer(Self.set.named(steps.flatMap(SearchPickerFlowTests.names) + timeline))
    let calls = SearchCalls(ApiCaller(server))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: ServerRows())
    ports.zone = { device.zone }
    let clock = SearchFlowContractTests.clock, newest = SearchFlowContractTests.newest
    // As it reads itself: its features say it has smart search, which "Photos that look like" needs.
    let smart = SearchServer(
      isGallery: newest.isGallery, hasOptions: newest.hasOptions, localTakenRange: newest.localTakenRange,
      favoritesAcrossSpaces: newest.favoritesAcrossSpaces, features: ["smartSearch"])
    let options = SearchOptionsModel(ports)

    // The session as the shell holds it; typing changes it as the field's rows do.
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    let typing = TypingModel()
    typing.change = { edit in edit(&session) }
    var kept: [SearchRecents] = []
    typing.keep = { kept.append($0) }

    func load(_ step: String) async {
      options.load(session.scope, session.state, on: newest, clock: clock, warmed: nil)
      await options.settled()
      #expect(Set(SearchPickerFlowTests.names(step)).isSubset(of: Set(server.served)), "\(step): every list asked for")
      #expect(server.unmatched == [], "\(step): nothing the server would not answer")
    }
    func sections() -> [TypingSection] { typing.sections(typing.context(session, options: options.options, server: smart)) }
    func filters() -> [TypingItem] { sections().first { $0.id == "filters" }?.items ?? [] }

    await load("dimension-photos")

    // "ana": Anna by one typo, with her count; a tap adds her and empties the field.
    typing.text = "ana"
    #expect(sections().map(\.id) == ["filters", "smart"], "the Filters section, then Photos that look like")
    let anna = try #require(filters().first { $0.title == .plain(.verbatim("Anna")) })
    #expect(anna.count == 3 && !anna.isReturn)
    typing.perform(try #require(anna.primary))
    #expect(typing.text == "" && session.state.filters.people.map(\.name) == ["Anna"])
    await load("mode-photos-anna")

    // "24": 2024 by its ending, among the years photos with Anna have.
    typing.text = "24"
    let year = try #require(filters().first { $0.primary == .addFilter(.when, WidgetOption(id: "2024", label: .date(.year(2024)), count: 2)) })
    typing.perform(try #require(year.primary))
    #expect(session.state.filters.date == .year(2024))
    await load("mode-photos-anna-2024")

    // "Kyoto" + Return: the one exact name is the place, not a smart search; "Photos that look like" stays listed.
    typing.text = "Kyoto"
    #expect(filters().first?.isReturn == true && sections().last?.items.first?.primary == .lookLike("Kyoto"))
    #expect(typing.returnKey(typing.context(session, options: options.options, server: smart)))
    #expect(session.state.filters.place == SearchPlace(country: "Japan", city: "Kyoto") && session.state.query == .none)
    await load("mode-photos-anna-2024-kyoto")

    // The results of what was typed, and their count, agree.
    let total = try #require(options.options.lists.total)
    let source = SearchTimeline(SearchPlan(session.scope, session.state, on: newest, clock: clock), beside: .main(.both), ports)
    let seen = await states(of: source) { $0.count == total }
    #expect(seen.last?.count == total && server.unmatched == [])

    // Ended, it is a recent, kept for the account; tapping it brings the whole search back.
    let ended = session
    typing.follow(from: ended, to: nil)
    #expect(kept.last?.searches.first == SearchRecent(ended.state))
    session.state = SearchState()
    let recent = try #require(sections().first { $0.id == "recent" }?.items.first)
    typing.perform(try #require(recent.primary))
    #expect(session.state.filters == ended.state.filters)
  }
}
