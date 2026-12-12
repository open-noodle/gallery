import CoreAPI
import CoreHTTP
import CoreModel
import CoreREST
@testable import FeatureSearch
import FeatureShell
import Foundation
import GalleryStrings
import Testing
@testable import UITimeline

/// Albums and spaces as where a search looks (search spec 6.8, slice 21h), through every seam below the screen, against the
/// recorded server: typing's `/` list and `@` rows, the shell moving the search when a page is pushed and bringing it back
/// when it is popped, the people translated on the way, and the requests `SearchCalls` builds, each one the real server
/// answered. Anna, set in the Library, is dropped in the Family space and said to be; Quinn, chosen there, goes as the space's
/// own bare id with `spacePersonIds` and nothing the server refuses beside it; Back brings the Library's very request back.
@MainActor
@Suite(.timeLimit(.minutes(2)))
struct SearchScopeFlowTests {
  static let set = SearchFlowContractTests.set
  let en = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

  @Test func filtersMoveIntoASpaceAndBack() async throws {
    let me = Self.set.id("user:me"), family = Self.set.id("space:family")
    let device = try await Device(user: me)
    defer { Task { await device.close() } }
    let steps = ["dimension-photos", "mode-photos-anna", "scope-space", "screen-space-quinn"]
    let answers = [
      "mode-photos-anna-timeline-buckets", "mode-photos-anna-timeline-bucket-2023-09-01", "mode-photos-anna-timeline-bucket-2024-06-01",
      "screen-space-quinn-timeline-buckets", "screen-space-quinn-timeline-bucket-2023-08-01",
    ]
    let server = ContractServer(Self.set.named(steps.flatMap(SearchPickerFlowTests.names) + answers))
    let calls = SearchCalls(ApiCaller(server))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: ServerRows())
    ports.zone = { device.zone }
    let clock = SearchFlowContractTests.clock, newest = SearchFlowContractTests.newest
    let options = SearchOptionsModel(ports)

    // The shell and typing as App wires them. The spaces list has not been read yet.
    let shell = ShellModel(ShellBar(registered: Set(ShellPlace.allCases)))
    shell.searchable = { _, route in
      if case let .scope(scope) = PageSearch(route, view: .both, user: me) { .page(scope, anchor: nil) } else { .none }
    }
    var said: [String] = []
    let en = en
    shell.searchMoved = { dropped, into in if let text = SearchWords.dropped(dropped, into: into, en) { said.append(text) } }
    let typing = TypingModel()
    typing.change = { shell.changeSearch($0) }
    typing.scopes = { [SearchScopeEntry(.space(family), name: "Family", count: 3)] }
    typing.moveScope = { scope in
      switch scope {
      case .photos: shell.searchInLibrary()
      case let .space(id): shell.open(.space(id))
      default: break
      }
    }
    typing.back = { shell.searchBack() }

    func session() throws -> SearchSession { try #require(shell.search) }
    func load(_ step: String) async throws {
      let s = try session()
      options.load(s.scope, s.state, on: newest, clock: clock, warmed: nil)
      await options.settled()
      #expect(Set(SearchPickerFlowTests.names(step)).isSubset(of: Set(server.served)), "\(step): every list asked for")
      #expect(server.unmatched == [], "\(step): nothing the server would not answer")
    }
    /// What the page's grid asks for now, and that the server answered it.
    func results(_ answered: String) async throws -> SearchParams {
      let s = try session()
      let plan = SearchPlan(s.scope, s.state, on: newest, clock: clock)
      let source = SearchTimeline(plan, beside: SearchSessionModelPage.of(s.scope), ports)
      _ = await states(of: source) { _ in true }
      #expect(server.served.contains(answered) && server.unmatched == [], "\(answered) answered: \(server.unmatched)")
      return plan.params
    }
    func row(_ text: String, in section: String) throws -> TypingEffect {
      typing.text = text
      let list = typing.sections(typing.context(try session(), options: options.options, server: newest))
      return try #require(list.first { $0.id == section }?.items.first?.primary, "\(text) lists in \(section)")
    }

    // The Library, with Anna picked from `@`.
    shell.select(.search)
    try await load("dimension-photos")
    typing.perform(try row("@anna", in: "people"))
    #expect(try session().state.filters.people.map(\.name) == ["Anna"])
    try await load("mode-photos-anna")
    let original = try await results("mode-photos-anna-timeline-buckets")
    #expect(original.personIds == ["person:\(Self.set.id("person:anna"))"] && original.withSharedSpaces == true)

    // `/` → Family: the space's page is pushed and the search moves there. Anna, the viewer's own, is dropped, and said to be.
    typing.perform(try row("/fam", in: "scopes"))
    #expect(shell.paths[.photos] == [.space(family)])
    #expect(try session().scope == .space(family) && session().state.filters.people.isEmpty)
    #expect(said == ["Anna isn't in this space"])
    try await load("scope-space")

    // Quinn, the space's own, from `@`: his bare id as `spacePersonIds`, with the space and nothing the server refuses.
    typing.perform(try row("@quinn", in: "people"))
    try await load("screen-space-quinn")
    let inSpace = try await results("screen-space-quinn-timeline-buckets")
    #expect(inSpace.spaceId == "\(family)" && inSpace.spacePersonIds == ["\(Self.set.id("space-person:quinn"))"])
    #expect(inSpace.personIds == nil && inSpace.albumId == nil && inSpace.withSharedSpaces == nil && inSpace.withPartners == nil)

    // The `/` list offers the Library, which is also the way back, so no "Back to" beside it.
    typing.text = "/"
    let slash = typing.sections(typing.context(try session(), options: options.options, server: newest))
    #expect(slash.first?.items.map(\.id) == ["scope-library"])

    // Back, as the page's back button or a swipe does it: the Library again, Anna back, Quinn dropped and said to be; its
    // request is the one it sent before, and the server answers it again.
    shell.paths[.photos] = []
    #expect(try session().scope == .photos() && session().depth == 0)
    #expect(said.last == "Quinn isn't in your Library")
    try await load("mode-photos-anna")
    #expect(try await results("mode-photos-anna-timeline-buckets") == original)
  }
}

/// The page's own timeline, which results stand beside, as `SearchSessionModel.page` names it.
enum SearchSessionModelPage {
  static func of(_ scope: SearchScope) -> TimelineScope {
    switch scope {
    case let .photos(view): .main(view)
    case let .album(id), let .spaceAlbum(id): .album(id)
    case let .space(id): .space(id)
    default: .main(.both)
    }
  }
}
