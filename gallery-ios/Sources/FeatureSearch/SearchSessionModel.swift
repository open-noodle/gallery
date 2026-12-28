#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import Foundation
import GalleryStrings
import Observation
import SwiftUI
import UITimeline

/// The open search's results in its page's grid. The shell owns the session, its value; this follows
/// it: the page's grid shows the results of what it asks, and its own photos again, where they stood, when it ends.
@MainActor @Observable
public final class SearchSessionModel {
  @ObservationIgnored public let feature: SearchFeature
  /// What is followed: the shell's session, and the grid of its page once that is there.
  public private(set) var session: SearchSession?
  public private(set) var results: SearchResults?
  @ObservationIgnored public private(set) weak var grid: TimelineModel?
  @ObservationIgnored private var shown: GridSearch?
  /// What the grid shows the results of.
  @ObservationIgnored private var asked: Asked?
  /// Read when the search opens, and kept while it stays open. Nil until then: no quick filter shows before the
  /// server says which it can do.
  public private(set) var server: SearchServer?
  @ObservationIgnored private var reading: Task<SearchServer, Never>?
  @ObservationIgnored private var starting: Task<Void, Never>?
  /// What the filters leave to choose from, with counts.
  public let options: SearchOptionsModel
  /// The pickers' sorts, as the user left them, kept by `storePrefs` with each change.
  public var prefs = SearchSheetPrefs() {
    didSet { if prefs != oldValue { storePrefs(prefs) } }
  }
  /// Where the sorts are kept: `AppSettings.searchSheetPrefs`.
  @ObservationIgnored public var storePrefs: (SearchSheetPrefs) -> Void = { _ in }

  /// The shell's: what changes in the session, and ✕.
  @ObservationIgnored public var change: ((inout SearchSession) -> Void) -> Void = { _ in }
  @ObservationIgnored public var close: () -> Void = {}
  /// A person page's name, for its placeholder.
  @ObservationIgnored public var name: (SearchScope) -> String? = { _ in nil }
  /// `searchLayout` as `AppSettings` keeps it: the Filters page's widgets and the quick filters.
  /// Nil while the user never arranged them: the catalogue's defaults.
  @ObservationIgnored public var storedLayout: () -> String? = { nil }
  /// Writes `searchLayout`: what `SearchLayout.toStore` says, after each edit.
  @ObservationIgnored public var storeLayout: (String?) -> Void = { _ in }
  /// The layout as edit mode left it, while this runs; read from `storedLayout` until the first edit.
  private var edited: SearchLayout?
  /// The account's pictures of faces, lent by People; without them faces are drawn as a symbol.
  @ObservationIgnored public var faces: Faces?
  /// Profile ids of the people updated last, newest first: the People picker's Recent row.
  @ObservationIgnored public var recentPeople: () -> [String] = { [] }
  /// Typing in the field: its text, the panel's list, the recent searches.
  public let typing = TypingModel()
  /// The keyboard is up: the typing panel shows, on the quick filter bar until something is typed, then in its place.
  public var isTyping = false {
    didSet {
      if isTyping, !oldValue {
        typesOn = false
        typing.opened()
      }
      if !isTyping, oldValue {
        // What is typed into a picker goes with the picker.
        let keeps = keepsText && typing.panel == nil
        typing.closePanel()
        typing.closed(keepsText: keeps)
      }
    }
  }
  @ObservationIgnored private var keepsText = false
  /// The keyboard was up when a picker or the Filters page put it away: it comes back once they are closed.
  @ObservationIgnored private var typesOn = false
  /// Albums' and spaces' covers, lent by App; without them a cover is its colour.
  @ObservationIgnored public var thumbs: Thumbs?
  /// The reader is offline or in read-only mode, for the actions typing offers.
  @ObservationIgnored public var isOffline: () -> Bool = { false }
  /// The search ended: App puts back what it changed for it.
  @ObservationIgnored public var ended: () -> Void = {}
  /// The selection's bar for a grid, with the page's actions: drawn where the quick filter bar was while photos are
  /// selected. Nil: none, and the field stays alone.
  @ObservationIgnored public var selectionBar: ((TimelineModel) -> AnyView)?
  /// A photo's picture by its id, for the "Similar to this photo" token; nil where there is none.
  @ObservationIgnored public var picture: ((RemoteId) async -> CGImage?)?
  /// The picture of the photo the search finds photos like.
  public private(set) var similar: (id: RemoteId, image: CGImage)?
  /// Photos selected before the search opened stay selected: the page's own photos stay with them until a filter or a
  /// text asks for results, which would leave out what they do not find.
  public private(set) var keepsPage = false
  /// The grid's selectability before search made it selectable (C4).
  @ObservationIgnored private var wasSelectable: Bool?

  private struct Asked: Equatable {
    let scope: SearchScope
    let state: SearchState
    let grid: ObjectIdentifier
  }

  /// The grid of the page the search moved away from, which shows no results until the search comes back to that page.
  private struct Left {
    let grid: ObjectIdentifier
    let place: String
    let depth: Int
  }

  @ObservationIgnored private var left: Left?

  public init(_ feature: SearchFeature) {
    self.feature = feature
    options = SearchOptionsModel(feature.ports)
    typing.change = { [weak self] edit in self?.change(edit) }
    typing.finished = { [weak self] in self?.isTyping = false }
  }

  /// The answer for what is asked now is still to come.
  public var isBusy: Bool { session != nil && !keepsPage && (results?.state ?? .loading) == .loading }

  /// The grid shows something else than the answer: it is still to come, or it failed before any of it came. The photos
  /// there are dimmed, and no count is given of them.
  public var showsOther: Bool { isBusy || isFailed && results?.hasAnswer != true }

  /// The keyboard is up with nothing asked, typed or selected: ✕ leaves search in one tap instead of hiding the keyboard.
  public var leavesAtOnce: Bool { typing.isUntouched && session?.state.isEmpty != false && selectedCount == 0 }

  /// Photos are selected in the grid searched.
  public var selectedCount: Int { grid?.selected ?? 0 }

  /// The shell's session now, and the grid of its page; nil while that page has none yet.
  public func follow(_ now: SearchSession?, grid: TimelineModel?) {
    let was = session
    session = now
    if was != now { typing.follow(from: was, to: now) }
    guard let now else {
      isTyping = false
      typesOn = false
      // ✕, back, another tab: the page's own photos, where they stood before.
      forget()
      options.stop()
      left = nil
      if was != nil { ended() }
      return stop(at: was?.anchor)
    }
    if was == nil { forget() }
    readSimilar(now)
    // Moved to another page: the search stays open there with the keyboard hidden.
    let moved = was.map { $0.place != now.place || $0.depth != now.depth } ?? false
    if moved {
      isTyping = false
      typesOn = false
      typing.text = ""
    }
    loadOptions(now)
    guard let grid else { return }
    // The page left keeps its own photos, where they stood before the search; the grid given may still be its, until the
    // page the search moved to brings its own.
    if moved, let was, let shown, shown.grid === grid {
      left = Left(grid: ObjectIdentifier(grid), place: was.place, depth: was.depth)
      return stop(at: was.anchor)
    }
    if let left, left.grid == ObjectIdentifier(grid), left.place != now.place || left.depth != now.depth { return }
    left = nil
    if let shown, shown.grid !== grid { stop(at: moved ? was?.anchor : nil) }
    let ask = Asked(scope: now.scope, state: now.state, grid: ObjectIdentifier(grid))
    guard ask != asked else { return }
    asked = ask
    let target = shown ?? GridSearch(grid)
    let isFirst = shown == nil
    shown = target
    self.grid = grid
    grid.searchHeader = { [weak self] spot in
      guard let self else { return AnyView(EmptyView()) }
      return AnyView(SearchCount(model: self, grid: grid, spot: spot))
    }
    grid.onDrag = { [weak self] in self?.scrolled() }
    grid.onOpening = { [weak self] in
      guard let self, isTyping else { return false }
      scrolled()
      return true
    }
    // Results are selectable on every page (C4), lists included.
    if wasSelectable == nil {
      wasSelectable = grid.selectable
      grid.selectable = true
    }
    // A selection that flowed in stays with the page's own photos, which are what an empty search finds.
    if isFirst, now.state.isEmpty, grid.selected > 0 { keepsPage = true }
    // Nothing asked yet, in the page's own order: what the search finds is what the page shows. The photos stay as they
    // are, with nothing asked of the server and no tile drawn again, until a filter, a text or another order asks for results.
    let findsPage = now.state.isEmpty && now.state.sort == .newest && grid.index.size > 0
    if keepsPage, findsPage { return }
    if findsPage {
      starting?.cancel()
      starting = nil
      if target.results != nil { target.end(at: nil) }
      results = nil
      grid.isDimmed = false
      keepsPage = true
      return
    }
    keepsPage = false
    grid.isDimmed = true
    starting?.cancel()
    starting = Task { [feature] in
      let server = await self.readServer()
      guard !Task.isCancelled, self.asked == ask else { return }
      // A text or a similar photo the server cannot search (smart search off) is dropped before it is asked for: restored,
      // recalled or flowing in, it would only fail.
      let fitted = now.state.fitted(to: server, in: now.scope)
      if fitted != now.state { return self.change { $0.state = fitted } }
      target.show(feature.timeline(now.scope, now.state, on: server, beside: Self.page(now.scope)))
      self.results = target.results
    }
  }

  /// What the server can do, asked once per search: options and results wait for the same answer.
  private func readServer() async -> SearchServer {
    if let server { return server }
    let task = reading ?? Task { [feature] in await feature.capabilities() }
    reading = task
    let read = await task.value
    if reading == task {
      server = read
      reading = nil
    }
    return server ?? read
  }

  private func forget() {
    reading?.cancel()
    reading = nil
    server = nil
  }

  private func loadOptions(_ now: SearchSession) {
    let load = { [feature, options] (server: SearchServer) in
      options.load(now.scope, now.state, on: server, clock: feature.clock, warmed: feature.warmed[now.scope])
    }
    if let server { return load(server) }
    Task {
      let server = await readServer()
      guard session?.scope == now.scope, session?.state == now.state else { return }
      load(server)
    }
  }

  private func stop(at anchor: SearchAnchor?) {
    starting?.cancel()
    starting = nil
    asked = nil
    results = nil
    if let shown {
      shown.grid.searchHeader = nil
      shown.grid.onDrag = {}
      shown.grid.onOpening = { false }
      // What was selected among the results goes with them; a selection that flowed in and never met
      // results stays.
      if !keepsPage { shown.grid.view?.clearSelection() }
      shown.end(at: anchor.map { GridPlace(key: $0.key, y: $0.y) })
      if let wasSelectable { shown.grid.selectable = wasSelectable }
    }
    wasSelectable = nil
    keepsPage = false
    shown = nil
    grid = nil
  }

  /// The picture of a photo searched for photos like it, once per photo.
  private func readSimilar(_ now: SearchSession) {
    guard case let .similar(id) = now.state.query else {
      if similar != nil { similar = nil }
      return
    }
    guard similar?.id != id, let picture else { return }
    Task {
      guard let image = await picture(id), case .similar(id) = self.session?.state.query else { return }
      self.similar = (id, image)
    }
  }

  /// Every result's id, read anew: "Add all" (6.7.1). Empty while there are none, or they cannot be read.
  public func allResults() async -> [RemoteId] {
    guard let session else { return [] }
    let server = await readServer()
    let source = results?.source ?? feature.timeline(session.scope, session.state, on: server, beside: Self.page(session.scope))
    return (try? await source.all()) ?? []
  }

  /// The page's own timeline, which search results stand in for.
  static func page(_ scope: SearchScope) -> TimelineScope {
    switch scope {
    case let .photos(view): .main(view)
    case let .album(id), let .spaceAlbum(id): .album(id)
    case let .space(id): .space(id)
    default: .main(.both)
    }
  }

  // MARK: What the user does

  /// What typing matches against now: only what is loaded.
  public var typingContext: TypingContext? {
    guard let session else { return nil }
    return typing.context(
      session, options: options.options, server: server, selected: grid?.view?.chosen.count ?? 0, total: total, fixed: fixedPerson,
      isOffline: isOffline(), backName: session.trail.last.flatMap { name($0.scope) })
  }

  /// The name of the album or space searched, for the scope control: as App names it, or as its list does; nil while
  /// neither knows it.
  public func scopeName(_ scope: SearchScope) -> String? {
    if let named = name(scope) { return named }
    let listed: SearchScope = if case let .spaceAlbum(id) = scope { .album(id) } else { scope }
    return typing.scopes().first { $0.scope == listed }?.name
  }

  /// The panel's list for what is typed now.
  public var sections: [TypingSection] { typingContext.map(typing.sections) ?? [] }

  /// A row of the panel was tapped.
  @discardableResult
  public func perform(_ effect: TypingEffect) -> Task<Void, Never>? { typing.perform(effect, fixed: fixedPerson, context: typingContext) }

  /// Return in the field: the one exact suggestion, else photos that look like the text. True when something ran.
  @discardableResult public func submit() -> Bool { typingContext.map(typing.returnKey) ?? false }

  /// A token was taken out of the field: its value, or the "…" text.
  public func remove(_ token: FieldToken?) {
    change { session in
      if let token { session.state.remove(token) } else { session.state.clearQuery() }
    }
  }

  /// A finger scrolls the photos: the keyboard makes way for them. What is typed stays in the field, as do the filters: nobody
  /// asked for it to go, and a tap on the field goes on from there.
  func scrolled() {
    guard isTyping else { return }
    keepsText = true
    isTyping = false
    keepsText = false
  }

  /// A picker or the Filters page opens: the keyboard makes way for it. One opened from another keeps what the first found.
  func filtersOpened() {
    typesOn = typesOn || isTyping
    isTyping = false
  }

  /// The last of them closed, by its button or by a pull down: the keyboard comes back where it was up, to type on.
  func filtersClosed() {
    if typesOn, session != nil { isTyping = true }
    typesOn = false
  }

  public func sort(_ sort: SearchSort) { change { $0.state.setSort(sort) } }

  /// "Clear filters" where nothing matches: the text and every filter.
  public func clear() { change { $0.state = SearchState() } }

  public func retry() { results?.retry() }

  /// What the count capsule says.
  public func count(_ grouping: String?, strings: Strings) -> String {
    guard let session else { return "" }
    if keepsPage, let grid {
      return SearchWords.count(
        busy: false, total: grid.index.size, shown: grid.index.size, scope: session.scope, state: session.state, grouping: grouping,
        strings)
    }
    return SearchWords.count(
      busy: isBusy, failed: isFailed && results?.hasAnswer != true, total: results?.answer.total, shown: results?.index.size ?? 0, scope: session.scope, state: session.state,
      grouping: grouping, strings
    )
  }

  public var isNothing: Bool {
    guard let results else { return false }
    return SearchWords.isNothing(loading: results.state == .loading, total: results.answer.total, isComplete: results.answer.isComplete)
  }

  public var isFailed: Bool { results?.state == .failed }

  // MARK: Quick filters and pickers

  /// The user's arrangement, read with its versioning rules; written only by an edit.
  public var layout: SearchLayout { edited ?? SearchLayout.read(storedLayout()) }

  /// An edit of the Filters page or the quick filters: the bar follows at once, and it is kept.
  public func save(_ layout: SearchLayout) {
    edited = layout
    storeLayout(layout.toStore)
  }

  /// What the quick filter bar draws now; nil until the server has said what it can do.
  public var quickBar: SearchQuickBar? {
    guard let session, let server else { return nil }
    return SearchQuickBar(
      layout.quickIds, state: session.state, scope: session.scope, server: server, options: options.options,
      wholeScope: options.whole.value)
  }

  /// How this page shows each widget it shows: one it fixes, the server lacks or the whole scope has none of is not here.
  public var pageStates: [SearchWidgetID: SearchWidgetState] {
    guard let session, let server else { return [:] }
    let shown = session.state.widgets(in: session.scope, on: server, options: options.options, wholeScope: options.whole.value)
    return Dictionary(shown.map { ($0.id, $0) }) { a, _ in a }
  }

  /// The widget as this page shows it.
  public func widget(_ id: SearchWidgetID) -> SearchWidget { pageStates[id]?.descriptor ?? id.descriptor }

  /// The results' total once it is known: "Show N photos".
  public var total: Int? {
    if keepsPage { return grid?.index.size }
    return results.flatMap { $0.answer.total ?? ($0.state == .loading ? nil : $0.index.size) }
  }

  /// "Nothing matches": up to two filters to drop, with what they would bring back.
  public var withouts: [SearchWithout] {
    guard let session else { return [] }
    return session.state.withouts(in: session.scope, options: options.options)
  }

  /// A person page's own person, always chosen.
  public var fixedPerson: SearchPerson? { session.flatMap { $0.scope.fixedPerson(named: name($0.scope)) } }

  /// Chooses `option` in `widget`, or takes it back.
  public func select(_ option: WidgetOption, in widget: SearchWidget) { change { widget.select(option, in: &$0.state.filters) } }

  /// A toggle's tap.
  public func flip(_ widget: SearchWidget) { change { widget.flip(&$0.state.filters) } }

  /// The picker's Clear: this widget's values, never a page's own.
  public func clear(_ widget: SearchWidgetID) { change { $0.state.clear(widget) } }

  public func filters(_ edit: @escaping (inout SearchFilters) -> Void) { change { edit(&$0.state.filters) } }

  /// An older server's cities, when a country is opened.
  public func cities(of country: String) { options.cities(of: country, clock: feature.clock) }
}
#endif
