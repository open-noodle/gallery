import CoreAPI
import CoreModel
import CoreREST
import Foundation
import Observation

extension SearchCalls: SearchOptionCalls {}

/// Search for one account: what the server can do, the Library's options read ahead of the first search, and the sources of
/// results. Later slices hold the session; this is what it asks.
@MainActor @Observable
public final class SearchFeature {
  @ObservationIgnored public let ports: SearchPorts
  /// As the last warm-up or search read it. Read again each time search starts.
  public private(set) var server: SearchServer?
  /// The unfiltered options of the scopes warmed up, so that the first search opens with counts (Flutter rule).
  public private(set) var warmed: [SearchScope: SearchOptions] = [:]
  @ObservationIgnored private var warming: Set<SearchScope> = []

  public init(_ ports: SearchPorts) { self.ports = ports }

  public var clock: SearchClock { SearchClock(now: ports.now(), zone: ports.zone()) }

  /// The server's abilities now, kept for what reads `server`. A server that cannot say is taken for stock Immich.
  public func capabilities() async -> SearchServer {
    let now = (try? await ports.options.capabilities()) ?? .stock
    server = now
    return now
  }

  /// The results of `state` in `scope`, for the grid of the page whose timeline is `page`, read around `near` first.
  public func timeline(
    _ scope: SearchScope, _ state: SearchState, on server: SearchServer, beside page: TimelineScope, near: SearchNear? = nil
  ) -> SearchTimeline {
    SearchTimeline(SearchPlan(scope, state, on: server, clock: clock), beside: page, ports, near: near)
  }

  // MARK: Warm-up

  /// When the Photos tab first shows: the unfiltered availability and lists of `scope`, once.
  public func warm(_ scope: SearchScope) {
    guard warmed[scope] == nil, warming.insert(scope).inserted else { return }
    Task { await self.prime(scope) }
  }

  /// What `warm` does, to its end. A list that fails is marked so; the search that opens asks again. A server that cannot be
  /// asked warms nothing, so that the next showing tries again.
  public func prime(_ scope: SearchScope) async {
    defer { warming.remove(scope) }
    guard let server = try? await ports.options.capabilities() else { return }
    self.server = server
    let plan = SearchPlan(scope, SearchState(), on: server, clock: clock)
    let calls = ports.options, params = plan.params
    var options: SearchOptions
    switch plan.options {
    case .none:
      options = .unsupported
    case .suggestions:
      options = SearchOptions(hasCounts: false)
      if let part = try? await calls.suggestions(params) { options.merge(part) } else { options.fail() }
    case .dimensions:
      options = SearchOptions()
      // Availability first, then every list on its own, as a search asks for them.
      if let part = try? await calls.options(params, []) { options.merge(part) } else { options.fail() }
      let parts = await withTaskGroup(of: (SearchDimension, SearchOptionsPart?).self) { group in
        for dimension in SearchDimension.allCases {
          group.addTask { (dimension, try? await calls.options(params, [dimension])) }
        }
        var out: [(SearchDimension, SearchOptionsPart?)] = []
        for await part in group { out.append(part) }
        return out
      }
      for (dimension, part) in parts.sorted(by: { $0.0.rawValue < $1.0.rawValue }) {
        if let part { options.merge(part) } else { options.fail([dimension]) }
      }
    }
    warmed[scope] = options
  }
}
