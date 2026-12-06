import CoreAPI
import CoreModel
import Foundation
import Observation

/// What the open search leaves to choose from, with counts (search spec 6.4, 6.5; the Flutter spec's "Loading order"): the
/// availability first, then every list on its own and in parallel, each shown as it lands, so a picker is usually ready
/// before it opens. An answer marked stale is shown and asked for again. An answer for filters no longer set is dropped. The
/// lists stay until they are replaced, so options never vanish while one is picked (#910).
@MainActor @Observable
public final class SearchOptionsModel {
  public private(set) var options = SearchOptions()
  /// Whether the whole scope has anything to filter by, whatever is set (#910's hide).
  public private(set) var whole = SearchScopeAvailability()
  /// Countries whose cities an older server is being asked for.
  public private(set) var citiesAsked: Set<String> = []
  @ObservationIgnored private let ports: SearchPorts
  @ObservationIgnored private var asked: Asked?
  @ObservationIgnored private var running: Task<Void, Never>?

  struct Asked: Equatable {
    let scope: SearchScope
    let state: SearchState
    let server: SearchServer
  }

  public init(_ ports: SearchPorts) { self.ports = ports }

  /// What `scope` and `state` leave, on `server`. `warmed` is the scope's unfiltered answer read ahead, shown until the
  /// first answer of this search lands.
  public func load(_ scope: SearchScope, _ state: SearchState, on server: SearchServer, clock: SearchClock, warmed: SearchOptions?) {
    let ask = Asked(scope: scope, state: state, server: server)
    guard ask != asked else { return }
    if asked?.scope != scope || asked?.server != server {
      options = warmed ?? SearchOptions()
      whole = SearchScopeAvailability()
      citiesAsked = []
      if let warmed { whole.remember(warmed, for: SearchState()) }
    }
    asked = ask
    running?.cancel()
    running = Task { await self.read(ask, clock) }
  }

  /// The search ended.
  public func stop() {
    running?.cancel()
    running = nil
    asked = nil
  }

  /// To its end, for tests: the answers for what was asked last.
  public func settled() async { await running?.value }

  private func isCurrent(_ ask: Asked) -> Bool { !Task.isCancelled && asked == ask }

  private func read(_ ask: Asked, _ clock: SearchClock) async {
    let plan = SearchPlan(ask.scope, ask.state, on: ask.server, clock: clock)
    let calls = ports.options, params = plan.params
    switch plan.options {
    case .none:
      options = .unsupported
    case .suggestions:
      options.restart(hasCounts: false)
      let part = try? await calls.suggestions(params)
      guard isCurrent(ask) else { return }
      if let part { options.merge(part) } else { options.fail() }
      // An older server's lists have no months; the timeline has them, without When's own filter.
      var undated = ask.state
      undated.filters.date = nil
      guard !undated.isQueryMode else { return options.fail([.time]) }
      let months = try? await ports.results.months(SearchPlan(ask.scope, undated, on: ask.server, clock: clock))
      guard isCurrent(ask) else { return }
      var dated = SearchOptionsPart()
      dated.months = months
      if months == nil { options.fail([.time]) } else { options.merge(dated) }
    case .dimensions:
      var attempt = 0
      while isCurrent(ask) {
        options.restart(hasCounts: true)
        await dimensions(ask, plan, clock)
        guard isCurrent(ask), options.isStale || (!ask.state.isEmpty && whole.isStale) else { return }
        try? await Task.sleep(for: staleRetryWait(attempt: attempt))
        attempt += 1
      }
    }
  }

  /// Availability, then every list at once. With filters set, the whole scope's availability too while it is not known.
  private func dimensions(_ ask: Asked, _ plan: SearchPlan, _ clock: SearchClock) async {
    let calls = ports.options, params = plan.params
    let first = try? await calls.options(params, [])
    guard isCurrent(ask) else { return }
    guard let first else { return options.fail() }
    options.merge(first)
    if ask.state.isEmpty { whole.remember(options, for: ask.state) }
    let unfiltered = ask.state.isEmpty || (whole.value != nil && !whole.isStale)
      ? nil : SearchPlan(ask.scope, SearchState(), on: ask.server, clock: clock).params
    enum Answer: Sendable {
      case list(SearchDimension, SearchOptionsPart?)
      case whole(SearchOptionsPart?)
    }
    await withTaskGroup(of: Answer.self) { group in
      for dimension in SearchDimension.allCases {
        group.addTask { .list(dimension, try? await calls.options(params, [dimension])) }
      }
      if let unfiltered { group.addTask { .whole(try? await calls.options(unfiltered, [])) } }
      for await answer in group {
        guard isCurrent(ask) else { return group.cancelAll() }
        switch answer {
        case let .list(dimension, part):
          if let part { options.merge(part) } else { options.fail([dimension]) }
        case let .whole(part):
          if let part { whole.refresh(part) }
        }
      }
    }
    if isCurrent(ask), ask.state.isEmpty { whole.remember(options, for: ask.state) }
  }

  /// An older server's cities of a country, asked for when the country is opened (spec 8).
  public func cities(of country: String, clock: SearchClock) {
    guard let ask = asked, options.lists.countries?.first(where: { $0.name == country })?.cities == nil,
      citiesAsked.insert(country).inserted
    else { return }
    let params = SearchPlan(ask.scope, ask.state, on: ask.server, clock: clock).params, calls = ports.options
    Task {
      let cities = try? await calls.cities(params, of: country)
      guard asked == ask else { return }
      citiesAsked.remove(country)
      options.setCities(cities ?? [], of: country)
    }
  }
}
