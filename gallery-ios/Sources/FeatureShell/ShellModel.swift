import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI

/// The places of the app. The first five are the bar's as it comes, in its order; the others are pages the user may put in it.
public enum ShellPlace: String, CaseIterable, Codable, Sendable, Identifiable {
  case photos, albums, spaces, library, search
  case people, places, map, memories, favorites, folders, cleanup
  case archive, trash, sharedLinks, partners
  public var id: String { rawValue }

  public var title: StringKey {
    switch self {
    // Not only photos: everything there is, the library itself. Its collections are the next place.
    case .photos: S.library
    case .albums: S.albums
    case .spaces: S.spaces
    case .library: S.collections
    case .search: S.search
    case .people: S.people
    case .places: S.places
    case .map: S.map
    case .memories: S.memories
    case .favorites: S.favorites
    case .folders: S.folders
    case .cleanup: S.cleanup
    case .archive: S.archive
    case .trash: S.trash
    case .sharedLinks: S.shared_links
    case .partners: S.partners
    }
  }

  /// As the Library's rows and shelves show the same pages.
  public var symbol: String {
    switch self {
    case .photos: "photo.on.rectangle.angled"
    case .albums: "rectangle.stack"
    case .spaces: "person.2"
    case .library: "books.vertical"
    case .search: "magnifyingglass"
    case .people: "person.crop.circle"
    case .places: "mappin.and.ellipse"
    case .map: "map"
    case .memories: "clock.arrow.circlepath"
    case .favorites: "heart"
    case .folders: "folder"
    case .cleanup: "sparkles"
    case .archive: "archivebox"
    case .trash: "trash"
    case .sharedLinks: "link"
    case .partners: "person.2.circle"
    }
  }

  /// Albums and Spaces: a bar the user arranged may hold only one of them, and the other then takes its place (`ShellBar.place`).
  var isPair: Bool { self == .albums || self == .spaces }

  /// The bar as it comes, never arranged: a phone's and a tablet's alike.
  static let standard: [ShellPlace] = [.photos, .albums, .spaces, .library, .search]

  /// Its stack holds the app's routes; cleanup's holds its own pages.
  public var hasRoutes: Bool { self != .cleanup }

  /// Always in the bar: Photos opens it and Search closes it. Without the Library in the bar, the account sheet leads to it.
  public var isFixed: Bool { self == .photos || self == .search }

  /// Its first page as a route, for what search asks of it; nil for the Photos tab's, which is no route.
  var firstPage: Route? {
    switch self {
    case .photos, .search: nil
    case .albums: .albums
    case .spaces: .spaces
    case .library: .library
    case .people: .people()
    case .places: .places
    case .map: .map
    case .memories: .memories
    case .favorites: .photoList(.favorites)
    case .folders: .folder("/")
    case .cleanup: .cleanup
    case .archive: .photoList(.archive)
    case .trash: .photoList(.trash)
    case .sharedLinks: .sharedLinks
    case .partners: .partners
    }
  }
}

/// What the page on top of a place is to search: App reads its route and its grid.
public enum ShellSearchable: Equatable, Sendable {
  /// It searches this, from where its grid stands now.
  case page(SearchScope, anchor: SearchAnchor?)
  /// A list, which searches itself.
  case list
  case none
}

/// A list being searched: the list page `route`, `depth` pages over the first page of `place`. It is not a
/// session: it is never saved, and the per-page rules of search do not apply to it.
public struct ListSearchOpen: Hashable, Sendable {
  public let place: String
  public let depth: Int
  public let route: Route

  public init(place: String, depth: Int, route: Route) {
    self.place = place
    self.depth = depth
    self.route = route
  }
}

/// Which places the bar has.
public struct ShellBar: Equatable, Sendable {
  /// The most places a bar has, Search with them: the system's bar on a phone shows five, and with a sixth puts the last ones,
  /// Search and the Library among them, behind a "More" tab (seen on the simulator).
  public static let most = 5
  /// On a tablet's wide window, as many as its bar shows without "More" in portrait: five as well. The shell keeps the bar at the
  /// bottom with a phone's size class (`ShellView`), and the system's bar then shows five on an iPad too, in portrait and in
  /// landscape. With the iPad's own size class the bar moves to the top and shows four and Search in portrait, six in landscape,
  /// the rest behind an arrow (iPad Air 11-inch, iOS 27.2 simulator).
  public static let mostWide = 5

  /// The most this bar has, by its width.
  public var limit: Int { isWide ? Self.mostWide : Self.most }

  /// What has a page.
  public var registered: Set<ShellPlace>
  /// A wide window (a tablet's): its bar is arranged apart.
  public var isWide: Bool
  /// The server has none, or it is not known yet whether it has.
  public var hasSpaces: Bool
  /// The server has cleanup; false until that is known.
  public var hasCleanup: Bool
  /// The server keeps a trash.
  public var hasTrash: Bool
  /// View only: nothing but the photos.
  public var readOnly: Bool
  /// The places the user arranged for a narrow window (a phone's), in their order. Nil: never arranged, so the bar is as it
  /// came, with both Albums and Spaces.
  public var chosen: [ShellPlace]?
  /// The same for a wide window (a tablet's), arranged apart. Nil: as it came, with both Albums and Spaces.
  public var chosenWide: [ShellPlace]?

  public init(
    registered: Set<ShellPlace>, isWide: Bool = false, hasSpaces: Bool = true, hasCleanup: Bool = false,
    hasTrash: Bool = true, readOnly: Bool = false, chosen: [ShellPlace]? = nil, chosenWide: [ShellPlace]? = nil
  ) {
    self.registered = registered
    self.isWide = isWide
    self.hasSpaces = hasSpaces
    self.hasCleanup = hasCleanup
    self.hasTrash = hasTrash
    self.readOnly = readOnly
    self.chosen = chosen
    self.chosenWide = chosenWide
  }

  /// What the user arranged for this width.
  public var current: [ShellPlace]? { isWide ? chosenWide : chosen }

  /// It has a page, and the server has what the page shows. A chosen place that is not is left out of the bar, never an empty tab.
  public func offers(_ place: ShellPlace) -> Bool {
    guard registered.contains(place) else { return false }
    switch place {
    case .spaces: return hasSpaces
    case .cleanup: return hasCleanup
    case .trash: return hasTrash
    default: return true
    }
  }

  public var places: [ShellPlace] {
    guard let current else { return standard }
    return Self.fitted(Self.arranged(current).filter(offers), limit)
  }

  /// What the bar shows now, as the place to start arranging from.
  public var arrangement: [ShellPlace] { current.map(Self.arranged) ?? standard }

  /// As it came: Albums and Spaces both, on a phone as on a tablet; what has no page yet, or the server does not have, left out.
  private var standard: [ShellPlace] { ShellPlace.standard.filter(offers) }

  /// Each place once, Photos first, Search last.
  static func arranged(_ list: [ShellPlace]) -> [ShellPlace] {
    var middle: [ShellPlace] = []
    for place in list where !place.isFixed && !middle.contains(place) { middle.append(place) }
    return [.photos] + middle + [.search]
  }

  /// No more than `limit`: the last of the others go, never one that is fixed.
  static func fitted(_ list: [ShellPlace], _ limit: Int) -> [ShellPlace] {
    var list = list
    while list.count > limit, let last = list.lastIndex(where: { !$0.isFixed }) { list.remove(at: last) }
    return list
  }

  /// Where someone who is at `place` is when the bar was `before`. Of Albums and Spaces, the one left in an arranged bar takes the
  /// place of the one that left it; when a bar with both becomes one with only one of them, the Library holds what left it, unless
  /// the server turned out not to have it (then the Library has no row for it either).
  func place(_ place: ShellPlace, after before: ShellBar) -> ShellPlace {
    let now = places
    if now.contains(place) { return place }
    if place.isPair {
      let hadBoth = before.places.filter(\.isPair).count == 2
      if hadBoth, offers(place), now.contains(.library) { return .library }
      if let other = now.first(where: \.isPair) { return other }
      if now.contains(.library) { return .library }
    }
    return now.first ?? .photos
  }
}

/// Where the user is: a place of the bar, and what was opened in each.
@MainActor @Observable
public final class ShellModel {
  public private(set) var place: ShellPlace {
    // Another tab ends a list's search.
    didSet { if let open = listSearch, open.place != place.rawValue { listSearch = nil } }
  }
  public var paths: [ShellPlace: [Route]] {
    didSet {
      followPaths()
      followListSearch()
      for (place, path) in paths where path.count > (oldValue[place]?.count ?? 0) { if let top = path.last { opened(top) } }
    }
  }
  public private(set) var bar: ShellBar
  /// What a place does when it is tapped while it shows and nothing is open in it, or whenever it is tapped.
  @ObservationIgnored public var onAgain: [ShellPlace: () -> Void] = [:]
  @ObservationIgnored public var onTap: [ShellPlace: () -> Void] = [:]
  /// A place that cannot be gone to.
  @ObservationIgnored public var onRefused: () -> Void = {}
  /// A page was opened on top of a place: typing's "Recently opened" keeps its albums and spaces.
  @ObservationIgnored public var opened: (Route) -> Void = { _ in }
  /// The search that is open, on a page of the place it names. One at a time; the shell owns it, and the
  /// pages show its results.
  public private(set) var search: SearchSession?
  /// What the page on top of a place searches. App answers from the page's route and its grid.
  @ObservationIgnored public var searchable: (ShellPlace, Route?) -> ShellSearchable = { _, _ in .none }
  /// Which spaces the timeline shows, for the people a moving search takes along. App reads the spaces list.
  @ObservationIgnored public var searchSpaces: () -> SearchSpaces = { SearchSpaces() }
  /// The search moved into `scope` and dropped these filters: App says so.
  @ObservationIgnored public var searchMoved: (_ dropped: SearchFilters, _ into: SearchScope) -> Void = { _, _ in }
  /// The list being searched, while its page is in the stack; an item opened from it covers it until Back.
  public private(set) var listSearch: ListSearchOpen? {
    didSet { if listSearch != oldValue { listSearchChanged(oldValue, listSearch) } }
  }
  /// A list's search began or ended: App starts or ends it on the list's model.
  @ObservationIgnored public var listSearchChanged: (_ was: ListSearchOpen?, _ now: ListSearchOpen?) -> Void = { _, _ in }

  /// The list being searched is on top of the place the user is in: its field shows and the tab bar gives way to it.
  public var isListSearchShown: Bool {
    guard let listSearch else { return false }
    return listSearch.place == place.rawValue && (paths[place] ?? []).count == listSearch.depth
  }

  /// ✕ on a list's search: the list is as it was.
  public func endListSearch() { listSearch = nil }

  /// The list searched is still in its tab's stack, where it was; anything else ends its search. Pages opened over it only
  /// cover it.
  private func followListSearch() {
    guard let open = listSearch else { return }
    let path = ShellPlace(rawValue: open.place).map { paths[$0] ?? [] } ?? []
    let isThere = path.count >= open.depth && (open.depth == 0 || path[open.depth - 1] == open.route)
    if !isThere { listSearch = nil }
  }

  public init(_ bar: ShellBar, saved: Saved = Saved()) {
    self.bar = bar
    // Search is a button, not a place: an earlier version may have saved it as one.
    let known = saved.place.flatMap { ShellPlace(rawValue: $0) }.flatMap { $0 == .search ? nil : $0 } ?? .photos
    place = bar.place(known, after: bar)
    paths = [:]
    if bar.readOnly { place = .photos }
    for (name, path) in saved.paths { if let place = ShellPlace(rawValue: name) { paths[place] = path } }
    // Only where it was: on the page it started on, in the place the user is in.
    if let open = saved.search, !bar.readOnly, open.place == place.rawValue, (paths[place] ?? []).count == open.depth { search = open }
  }

  /// A tap on a place of the bar.
  public func select(_ to: ShellPlace) {
    if bar.readOnly, to != .photos { return onRefused() }
    guard bar.places.contains(to) else { return }
    // A button, not a page: it searches where the user is.
    if to == .search { return startSearch() }
    onTap[to]?()
    // Another tab ends the search. Only a tablet's bar stays while searching.
    if search != nil {
      search = nil
      if to == place { return }
    }
    // A list's search too; another tab ends it as the place changes.
    if isListSearchShown, to == place { return endListSearch() }
    guard to == place else { return go(to) }
    // Its first page before anything else: what was opened there closes.
    if let path = paths[to], !path.isEmpty {
      paths[to] = []
    } else {
      onAgain[to]?()
    }
  }

  public func set(_ bar: ShellBar) {
    guard bar != self.bar else { return }
    // Read-only mode has no search.
    if bar.readOnly {
      search = nil
      listSearch = nil
    }
    let before = self.bar
    self.bar = bar
    let to = bar.readOnly ? .photos : bar.place(place, after: before)
    if to != place { go(to) }
  }

  /// To another place. What was opened in the one left closes: coming back there starts at its first page, the list of
  /// spaces or of albums, not the space or album that was open.
  private func go(_ to: ShellPlace) {
    paths[place] = nil
    place = to
  }

  // MARK: Search

  /// On the page on top of the place the user is in. A page with nothing of its own to search sends it to the Photos tab, where
  /// the Library is searched; the place left keeps its stack (a search-only exception to `go`).
  public func startSearch() {
    if bar.readOnly { return onRefused() }
    guard search == nil, !isListSearchShown else { return }
    let top = paths[place]?.last ?? place.firstPage
    switch searchable(place, top) {
    case let .page(scope, anchor):
      search = SearchSession(place: place.rawValue, depth: paths[place]?.count ?? 0, scope: scope, anchor: anchor)
      return
    case .list:
      // A list searches itself, where it is.
      if let top {
        listSearch = ListSearchOpen(place: place.rawValue, depth: paths[place]?.count ?? 0, route: top)
        return
      }
    case .none: break
    }
    place = .photos
    // The Library: the Photos tab's own page, unless what is open there has a scope of its own.
    if case let .page(scope, anchor) = searchable(.photos, paths[.photos]?.last) {
      search = SearchSession(place: ShellPlace.photos.rawValue, depth: paths[.photos]?.count ?? 0, scope: scope, anchor: anchor)
      return
    }
    paths[.photos] = []
    guard case let .page(scope, anchor) = searchable(.photos, nil) else { return }
    search = SearchSession(place: ShellPlace.photos.rawValue, depth: 0, scope: scope, anchor: anchor)
  }

  /// ✕: where the user is, with every page of the stack still there.
  public func endSearch() { search = nil }

  /// A link to search (a widget's): the Library is searched from the Photos tab's first page, with nothing set, in place of any
  /// search that was open; the place left keeps its stack, as for the Library jump.
  public func searchFromLink() {
    if bar.readOnly { return onRefused() }
    guard case let .page(scope, anchor) = searchable(.photos, nil) else { return }
    search = nil
    listSearch = nil
    place = .photos
    if !(paths[.photos] ?? []).isEmpty { paths[.photos] = [] }
    search = SearchSession(place: ShellPlace.photos.rawValue, depth: 0, scope: scope, anchor: anchor)
  }

  /// A link to the Spaces: their tab at its first page, or their list in the Library when the bar was arranged without it.
  /// Nothing moves on a server without Spaces.
  public func showSpacesFromLink() {
    if bar.readOnly { return onRefused() }
    guard bar.offers(.spaces) else { return }
    search = nil
    listSearch = nil
    if bar.places.contains(.spaces) {
      if place != .spaces { go(.spaces) }
      if !(paths[.spaces] ?? []).isEmpty { paths[.spaces] = [] }
    } else if paths[.library]?.last != .spaces || place != .library {
      open(.spaces, in: .library)
    }
  }

  /// From elsewhere: a photo's Similar photos, a tag chip, a person's menu. Search opens on the Library, at
  /// the Photos tab's root, with what `start` names alone, in place of any search that was open; the place left keeps its stack,
  /// as for the Library jump. People the Library cannot take are dropped, and said to be.
  public func searchLibrary(_ start: SearchStart) {
    if bar.readOnly { return onRefused() }
    guard case let .page(scope, anchor) = searchable(.photos, nil) else { return }
    search = nil
    place = .photos
    if !(paths[.photos] ?? []).isEmpty { paths[.photos] = [] }
    var now = SearchSession(place: ShellPlace.photos.rawValue, depth: 0, scope: scope, anchor: anchor)
    now.state = start.state
    let moved = start.state.filters.moved(
      from: start.from, to: scope, isQuery: start.state.isQueryMode, spaces: searchSpaces(), keepsFixed: true)
    now.state.filters = moved.kept
    search = now
    if !moved.dropped.people.isEmpty { searchMoved(moved.dropped, scope) }
  }

  /// "Library": searches the Library with the filters. In the Photos tab its pages close back to the Library; from
  /// another tab the search goes to the Photos tab and that tab keeps its stack (a search-only exception to `go`), so that
  /// "Back to …" can return there.
  public func searchInLibrary() {
    guard var now = search, case let .page(scope, anchor) = searchable(.photos, nil) else { return }
    let dropped = now.library(scope, place: ShellPlace.photos.rawValue, anchor: anchor, spaces: searchSpaces())
    // The session first: the stack that follows is already its.
    search = now
    place = .photos
    if !(paths[.photos] ?? []).isEmpty { paths[.photos] = [] }
    searchMoved(dropped, scope)
  }

  /// "Back to …": back to the page the search moved on from. In the same tab that is Back; in another tab, the tab
  /// whose stack was kept for it.
  public func searchBack() {
    guard var now = search, let stop = now.trail.last, let tab = ShellPlace(rawValue: stop.place) else { return }
    if now.backStop != nil, let here = ShellPlace(rawValue: now.place) { return back(in: here) }
    guard (paths[tab] ?? []).count == stop.depth else { return }
    let dropped = now.back(spaces: searchSpaces())
    search = now
    place = tab
    searchMoved(dropped, now.scope)
  }

  /// What the search holds changes: its filters, text or sort, or where its grid stood.
  public func changeSearch(_ change: (inout SearchSession) -> Void) {
    guard var now = search else { return }
    change(&now)
    if now != search { search = now }
  }

  /// `route` on top of `tab` is the page the open search started on: its back ends the search first.
  public func isSearchStart(_ route: Route, in tab: ShellPlace) -> Bool {
    if let open = listSearch, open.place == tab.rawValue, open.depth > 0, let path = paths[tab], path.count == open.depth {
      return path.last == route
    }
    guard let search, search.place == tab.rawValue, search.backStop == nil, let path = paths[tab], path.count == search.depth
    else { return false }
    return path.last == route
  }

  /// The back of the page on top of `tab`: on the page a search started on it ends the search, and the page stays (back's
  /// order: selection, then search, then the page). Elsewhere it leaves the page, and a search moved there goes back
  /// with it.
  public func back(in tab: ShellPlace) {
    if let search, search.place == tab.rawValue, search.backStop == nil, (paths[tab] ?? []).count == search.depth {
      return endSearch()
    }
    // A list's search the same: it ends first, and the list stays.
    if let open = listSearch, open.place == tab.rawValue, (paths[tab] ?? []).count == open.depth { return endListSearch() }
    guard var path = paths[tab], !path.isEmpty else { return }
    path.removeLast()
    paths[tab] = path
  }

  /// A search lives on its page. A page with a scope opened over it takes the search along; going back from a
  /// page the search moved to brings it back; any other change of the page on top ends it.
  private func followPaths() {
    guard var now = search, let tab = ShellPlace(rawValue: now.place) else { return }
    let path = paths[tab] ?? []
    if path.count == now.depth { return }
    if path.count == now.depth + 1, let top = path.last, case let .page(scope, _) = searchable(tab, top) {
      let dropped = now.move(to: scope, place: now.place, depth: path.count, spaces: searchSpaces())
      search = now
      return searchMoved(dropped, scope)
    }
    if path.count < now.depth, now.backStop != nil {
      let dropped = now.back(to: path.count, spaces: searchSpaces())
      if now.depth == path.count {
        search = now
        return searchMoved(dropped, now.scope)
      }
    }
    search = nil
  }

  public func open(_ route: Route, in place: ShellPlace? = nil) {
    if let place, place != self.place, bar.places.contains(place), !bar.readOnly { go(place) }
    // Cleanup's stack is its own: what opens from it goes over the Library, which is always in the bar.
    if !self.place.hasRoutes { go(bar.places.contains(.library) ? .library : .photos) }
    paths[self.place, default: []].append(route)
  }

  // MARK: Restoring

  public struct Saved: Codable, Equatable, Sendable {
    public var place: String?
    public var paths: [String: [Route]]
    /// The search that was open, its scope, filters, text, sort and where the grid stood before it.
    public var search: SearchSession?

    public init(place: String? = nil, paths: [String: [Route]] = [:], search: SearchSession? = nil) {
      self.place = place
      self.paths = paths
      self.search = search
    }

    private enum Keys: String, CodingKey { case place, paths, search }

    /// What a later version saved is not an error. A path with a destination this version does not know is none.
    public init(from decoder: any Decoder) throws {
      let box = try decoder.container(keyedBy: Keys.self)
      place = (try? box.decodeIfPresent(String.self, forKey: .place)) ?? nil
      search = (try? box.decodeIfPresent(SearchSession.self, forKey: .search)) ?? nil
      paths = [:]
      guard let inner = try? box.nestedContainer(keyedBy: Name.self, forKey: .paths) else { return }
      for key in inner.allKeys { paths[key.stringValue] = try? inner.decode([Route].self, forKey: key) }
    }

    private struct Name: CodingKey {
      let stringValue: String
      var intValue: Int? { nil }
      init?(stringValue: String) { self.stringValue = stringValue }
      init?(intValue: Int) { nil }
    }
  }

  public var saved: Saved {
    let open = paths.filter { !$0.value.isEmpty }.map { ($0.key.rawValue, $0.value) }
    return Saved(place: place.rawValue, paths: Dictionary(uniqueKeysWithValues: open), search: search)
  }
}

/// A link that came while nobody was signed in waits for the sign-in, once.
@MainActor @Observable
public final class PendingLink {
  public private(set) var waiting: Route?

  public init(_ waiting: Route? = nil) { self.waiting = waiting }

  /// Where to go now, if anywhere.
  /// `server` is the signed-in session's address: links to it are followed, links to any other server never.
  public func receive(_ link: String, signedIn: Bool, server: String? = nil) -> Route? {
    switch DeepLinkParser.parse(link, signedIn: signedIn, server: server) {
    case let .open(route): return route
    case let .needsSession(route):
      waiting = route
      return nil
    case .unsupported: return nil
    }
  }

  public func signedIn() -> Route? {
    defer { waiting = nil }
    return waiting
  }
}
