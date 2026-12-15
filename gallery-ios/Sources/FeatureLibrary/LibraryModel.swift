import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion

/// How many photos a list has, and its first for a cover. `cover` is nil for an empty one.
public struct ListSummary: Hashable, Sendable {
  public var count: Int
  public var cover: RowKey?
  /// 0xRRGGBB of the cover, 0 where it is not known.
  public var color: UInt32

  public init(count: Int, cover: RowKey?, color: UInt32) {
    self.count = count
    self.cover = cover
    self.color = color
  }

  public static let empty = ListSummary(count: 0, cover: nil, color: 0)

  /// Of what a timeline says; an index that cannot be read is said as empty, the page says why. Nil while it is read.
  public init?(_ state: TimelineState) {
    switch state {
    case .loading: return nil
    case .failed: self = .empty
    case let .ready(snapshot):
      self = snapshot.count == 0 ? .empty : ListSummary(count: snapshot.count, cover: snapshot.key(0), color: snapshot.colors[0] & 0xFF_FFFF)
    }
  }
}

/// Where a pin or a candidate shows: its name, and its cover or, without one, a symbol.
public struct PinFace: Hashable, Sendable {
  public var label: String
  public var cover: RowKey?
  public var color: UInt32
  public var symbol: String
  /// How many photos its page has, where that is known without reading them.
  public var count: Int?

  public init(_ label: String, cover: RowKey? = nil, color: UInt32 = 0, symbol: String, count: Int? = nil) {
    self.label = label
    self.cover = cover
    self.color = color
    self.symbol = symbol
    self.count = count
  }
}

/// What the Library reads and changes, from the app.
@MainActor public struct LibraryServices {
  /// One of the Library's lists, from the database: they open without the server.
  public var open: (LibraryList) -> any TimelineSource
  /// The photo library's albums; nil before anyone signed in.
  public var deviceAlbums: () -> AsyncThrowingStream<[DeviceAlbum], any Error> = { AsyncThrowingStream { $0.finish() } }
  /// Who shares their photos with the viewer, as synced.
  public var partners: () async -> [Partner] = { [] }
  public var pins: () -> [String]? = { nil }
  public var setPins: ([String]?) -> Void = { _ in }
  /// `libraryLayout`, the Collections page's arrangement, for this account; nil while never arranged.
  public var layout: () -> String? = { nil }
  public var setLayout: (String?) -> Void = { _ in }
  /// Whether an untouched Albums or Spaces section is shown: on iOS while the bar does not show its place
  /// (`CollectionsContext.shownBesideBar`). The page passes the bar's places in.
  public var untouchedShown: @Sendable (CollectionsSection) -> Bool = { _ in true }
  public var capabilities: () -> Capabilities = { .unknown }
  /// Days before the trash empties itself; nil while the server has not said.
  public var trashDays: () -> Int? = { nil }
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  public var trash: (any LibraryTrash)?
  /// What other features know of pages they own (albums, spaces): their face in the pinned row, and what may be pinned.
  public var faces: (Route) -> PinFace? = { _ in nil }
  public var candidates: () -> [(Route, String)] = { [] }
  /// The photos of a pinned page, from where that page reads them; nil for a page with none here.
  public var photos: (Route) -> (any TimelineSource)? = { _ in nil }
  /// The viewer over the Collections page, on the photo at `at` of a pinned page's photos, swiping through them.
  public var openPhoto: @MainActor (Route, IndexSnapshot, Int) -> Void = { _, _, _ in }
  /// Reads what `candidates` lists, while the pin sheet is open: with Spaces in the bar, the Library has no spaces shelf to
  /// read them, and the sheet offered none.
  public var readCandidates: @MainActor () async -> Void = {}
  /// The trash was emptied or restored: a sync brings the rows.
  public var changed: () -> Void = {}
  public var say: (String) -> Void = { _ in }
  public var feel: (Haptic) -> Void = { _ in }
  public let strings: Strings

  public init(open: @escaping (LibraryList) -> any TimelineSource, strings: Strings) {
    self.open = open
    self.strings = strings
  }
}

/// The trash on the server (`TrashController`). Each returns how many photos it changed.
public protocol LibraryTrash: Sendable {
  func empty() async throws -> Int
  func restoreAll() async throws -> Int
}

/// The Library's own lists, the photo library's albums and the pinned row. Summaries are read while the Library is seen.
@MainActor @Observable public final class LibraryModel {
  @ObservationIgnored public let services: LibraryServices
  public private(set) var summaries: [LibraryList: ListSummary] = [:]
  /// Those with photos, Recents first, then by name; nil until they are known.
  public private(set) var deviceAlbums: [DeviceAlbum]?
  public private(set) var partners: [Partner] = []
  public private(set) var pins: [Route]
  /// `libraryPins` as stored: the pins' texts as they were written, and those this app cannot read (another version's), kept.
  @ObservationIgnored private var stored: [String]
  /// The text each pin was stored as: its id in the layout's `pin:` widgets.
  @ObservationIgnored private var texts: [Route: String]
  /// The Collections page's arrangement (`libraryLayout`): which sections show where, and the pins placed on the page.
  public private(set) var layout: CollectionsLayout

  public init(_ services: LibraryServices) {
    self.services = services
    let saved = services.pins(), pins = Pins.read(saved), stored = saved ?? Pins.write(Pins.standard), texts = Pins.texts(stored)
    self.pins = pins
    self.stored = stored
    self.texts = texts
    layout = CollectionsLayout.read(services.layout(), pins: pins.map { texts[$0] ?? Pins.write([$0]).first ?? "" })
  }

  /// A pin's text: as it was stored, else as this app writes it.
  public func text(_ route: Route) -> String { texts[route] ?? Pins.write([route]).first ?? "" }

  /// The pins' texts, in their order.
  public var pinTexts: [String] { pins.map(text) }

  /// What the page draws against: the pins as `libraryPins` writes them, Spaces where the server has them, and the bar's rule.
  /// A pin whose page is not here (a deleted album) is not drawn, as in the row, and keeps its place.
  public var layoutContext: CollectionsContext {
    let shown = Set(shownPins.map { text($0.0) })
    return CollectionsContext(
      pins: pinTexts, hasSpaces: services.capabilities().contains(.sharedSpaces), untouchedShown: services.untouchedShown,
      pinShown: { shown.contains($0) }
    )
  }

  /// Keeps `layout` and writes it as `libraryLayout` (the page's editor saves through this).
  public func setLayout(_ layout: CollectionsLayout) {
    let was = self.layout
    self.layout = layout
    if layout.toStore != was.toStore || layout.isEdited != was.isEdited { services.setLayout(layout.toStore) }
  }

  /// The trash is there where the server keeps one. Unknown is absent.
  public func isOffered(_ list: LibraryList) -> Bool { list != .trash || services.capabilities().contains(.trash) }

  public func summary(_ list: LibraryList) -> ListSummary? { summaries[list] }

  /// While the Library is seen: every list's count and cover, the device's albums and the partners.
  public func run() async {
    let saved = services.pins()
    pins = Pins.read(saved)
    stored = saved ?? Pins.write(Pins.standard)
    texts = Pins.texts(stored)
    layout = CollectionsLayout.read(services.layout(), pins: pinTexts)
    keepPhotos()
    let partners = await services.partners()
    self.partners = partners.sorted { $0.user.name.localizedStandardCompare($1.user.name) == .orderedAscending }
    var readers: [Task<Void, Never>] = LibraryList.allCases.map { list in
      let source = services.open(list)
      return Task { [weak self] in
        for await state in source.states() {
          guard let summary = ListSummary(state) else { continue }
          self?.put(summary, list)
        }
      }
    }
    let albums = services.deviceAlbums()
    readers.append(Task { [weak self] in
      do {
        for try await all in albums { self?.deviceAlbums = Self.shown(all) }
      } catch {
        if self?.deviceAlbums == nil { self?.deviceAlbums = [] }
      }
    })
    await withTaskCancellationHandler {
      for reader in readers { await reader.value }
    } onCancel: {
      for reader in readers { reader.cancel() }
    }
  }

  private func put(_ summary: ListSummary, _ list: LibraryList) {
    if summaries[list] != summary { summaries[list] = summary }
  }

  /// With photos, Recents first, then by name.
  nonisolated static func shown(_ albums: [DeviceAlbum]) -> [DeviceAlbum] {
    albums.filter { $0.count > 0 }.sorted {
      if ($0.kind == .library) != ($1.kind == .library) { return $0.kind == .library }
      let order = $0.name.localizedStandardCompare($1.name)
      return order == .orderedSame ? $0.id < $1.id : order == .orderedAscending
    }
  }

  // MARK: the pinned row

  /// What a pin shows; nil for one whose page is not here (it keeps its place).
  public func face(_ route: Route) -> PinFace? {
    let s = services.strings
    switch route {
    case let .photoList(list):
      guard isOffered(list) else { return nil }
      let summary = summaries[list]
      return PinFace(
        s(Self.title(list)), cover: summary?.cover, color: summary?.color ?? 0, symbol: Self.symbol(list), count: summary?.count)
    case let .deviceAlbum(id):
      guard let album = deviceAlbums?.first(where: { $0.id == id }) else { return nil }
      return PinFace(Self.name(album, s), symbol: "iphone", count: album.count)
    case let .partner(id):
      guard let partner = partners.first(where: { $0.id == id }) else { return nil }
      return PinFace(s(S.partner_list_user_photos, ["user": .text(partner.user.name)]), symbol: "person.2")
    default: return services.faces(route)
    }
  }

  /// The pins that show, in their order.
  public var shownPins: [(Route, PinFace)] { pins.compactMap { route in face(route).map { (route, $0) } } }

  /// What the Pinned row draws: the shown pins that have no widget of their own on the page, in `libraryPins`' order.
  public var rowPins: [(Route, PinFace)] {
    let row = Set(layout.rowPins(layoutContext))
    return shownPins.filter { row.contains(text($0.0)) }
  }

  /// Whether the Pinned row is drawn: always in edit mode, where pins are dropped on it; otherwise while it has a pin to show,
  /// or its "+" (something may be pinned here), unless every pin has a widget of its own on the page. A pin whose page is not
  /// here still sits in the row, unseen: the row and its "+" stay, as before #1425.
  public func drawsPinnedRow(isEditing: Bool) -> Bool {
    if isEditing || !rowPins.isEmpty { return true }
    let everyPinPlaced = !pins.isEmpty && layout.rowPins(layoutContext).isEmpty
    return canPin && !services.isReadOnly() && !everyPinPlaced
  }

  /// What may be pinned and is not, by name.
  public var candidates: [(Route, String)] {
    let s = services.strings
    let lists = LibraryList.allCases.filter(isOffered).map { (Route.photoList($0), s(Self.title($0))) }
    let partners = partners.map { (Route.partner($0.id), s(S.partner_list_user_photos, ["user": .text($0.user.name)])) }
    let device = (deviceAlbums ?? []).map { (Route.deviceAlbum($0.id), Self.name($0, s)) }
    return (lists + services.candidates() + partners + device).filter { !pins.contains($0.0) }
  }

  public var canPin: Bool { pins.count < Pins.most && !candidates.isEmpty }

  /// What may be pinned whose name holds `query`, in sections: the Library's pages, albums, spaces, then the rest.
  public func candidates(matching query: String) -> [(PinGroup, [(Route, String)])] { PinGroup.sections(candidates, matching: query) }

  /// At the end of the row; with the Pinned row hidden, a tile at the start of the page instead, so it is never out of sight.
  public func pin(_ route: Route) {
    let was = pins
    edit { Pins.add($0, route) }
    guard pins != was else { return }
    var next = layout
    next.pinned(text(route), layoutContext)
    if next.isSameArrangement(as: layout) == false { setLayout(next) }
  }

  /// Off the row, and its widget off the page if it has one.
  public func unpin(_ route: Route) {
    var next = layout
    _ = next.unpin(text(route), layoutContext)
    if next.isSameArrangement(as: layout) == false { setLayout(next) }
    edit { Pins.remove($0, route) }
  }

  /// The pins in this order, as `libraryPins` writes them (the Collections page's edit mode and its undo).
  public func setPins(_ texts: [String]) {
    for (route, text) in Pins.texts(texts) where self.texts[route] == nil { self.texts[route] = text }
    edit { _ in Pins.read(texts) }
  }

  /// The texts of the pins the row draws, in order.
  public var rowTexts: [String] { rowPins.map { text($0.0) } }

  /// The widgets the page draws, Hidden aside: the editor works among these.
  public var shownWidgets: Set<CollectionsWidgetID> {
    let c = layoutContext, isShown = layout.isShown(c)
    let all = CollectionsCatalogue.sections.map { CollectionsWidgetID.section($0) } + c.pins.map { .pin($0) }
    return Set(all.filter(isShown))
  }

  /// One place among those shown, earlier (-1) or later (1).
  public func step(_ route: Route, _ toward: Int) { edit { Pins.step($0, shown: self.shownPins.map(\.0), route, toward: toward) } }

  private func edit(_ change: ([Route]) -> [Route]) {
    let next = change(pins)
    guard next != pins else { return }
    pins = next
    stored = Pins.write(next, over: stored, texts: texts)
    services.setPins(stored)
    services.feel(.tick)
    keepPhotos()
  }

  // MARK: pins with a widget of their own

  /// The photos of a pinned page whose mosaic was seen, in its page's order; nil while they are read, and for a page with none
  /// here. The whole index is kept, for the viewer to swipe through; the mosaic asks for the few pictures it shows.
  public func pinPhotos(_ route: Route) -> IndexSnapshot? { photos[route] }

  /// How many photos a pin's page has: what its face says, else its photos once read.
  public func pinCount(_ route: Route) -> Int? { face(route)?.count ?? photos[route]?.count }

  private var photos: [Route: IndexSnapshot] = [:]
  /// One source per pin, opened the first time its mosaic is seen and kept while it is pinned: seen again, it goes on where it
  /// was, with its photos there at once. Only medium and large pins read one, twelve at most, and the three lists' sections.
  @ObservationIgnored private var photoSources: [Route: any TimelineSource] = [:]
  /// The reader of each index being seen, and how many views see it: a widget and its lifted copy share one.
  @ObservationIgnored private var photoReaders: [Route: (task: Task<Void, Never>, views: Int)] = [:]

  /// While a pin's mosaic is seen, until the view's task ends: its page's photos, as they change.
  public func readPhotos(_ route: Route) async {
    guard startReading(route) else { return }
    while !Task.isCancelled { try? await Task.sleep(for: .seconds(3600)) }
    stopReading(route)
  }

  private func startReading(_ route: Route) -> Bool {
    if let reader = photoReaders[route] {
      photoReaders[route] = (reader.task, reader.views + 1)
      return true
    }
    let source: any TimelineSource
    if let kept = photoSources[route] {
      source = kept
    } else if let made = services.photos(route) {
      photoSources[route] = made
      source = made
    } else {
      return false
    }
    let task = Task { [weak self] in
      for await state in source.states() {
        guard let self else { return }
        switch state {
        case .loading: continue
        case .failed: if photos[route] != nil { photos[route] = nil }
        case let .ready(snapshot): if photos[route] !== snapshot { photos[route] = snapshot }
        }
      }
    }
    photoReaders[route] = (task, 1)
    return true
  }

  private func stopReading(_ route: Route) {
    guard let reader = photoReaders[route] else { return }
    guard reader.views <= 1 else {
      photoReaders[route] = (reader.task, reader.views - 1)
      return
    }
    reader.task.cancel()
    photoReaders[route] = nil
    keepPhotos()
  }

  /// Lets go of the photos and sources of pages that are neither pinned nor one of the three lists' sections, once nothing
  /// reads them: an unpinned album's index is not kept.
  private func keepPhotos() {
    let kept = Set(pins).union(CollectionsSection.quickLists.compactMap(\.list).map { Route.photoList($0) }).union(photoReaders.keys)
    photoSources = photoSources.filter { kept.contains($0.key) }
    if photos.keys.contains(where: { !kept.contains($0) }) { photos = photos.filter { kept.contains($0.key) } }
  }

  // MARK: the trash

  public enum TrashAction: Sendable { case empty, restoreAll }

  /// Says how it went. Nothing is shown as done before the server says so; the rows follow with the next sync.
  @discardableResult public func run(_ action: TrashAction) async -> Bool {
    guard let trash = services.trash, !services.isOffline(), !services.isReadOnly() else { return false }
    let s = services.strings
    do {
      switch action {
      case .empty:
        let count = try await trash.empty()
        services.say(s(S.assets_permanently_deleted_count, ["count": .number(count)]))
      case .restoreAll:
        let count = try await trash.restoreAll()
        services.say(s(S.assets_restored_count, ["count": .number(count)]))
      }
      services.changed()
      return true
    } catch {
      services.feel(.reject)
      services.say(s(S.scaffold_body_error_occurred))
      return false
    }
  }

  // MARK: words

  public static func title(_ list: LibraryList) -> StringKey {
    switch list {
    case .favorites: S.favorites
    case .videos: S.videos
    case .recentlyAdded: S.recently_added
    case .recentlyTaken: S.recently_taken
    case .archive: S.archive
    case .trash: S.trash
    }
  }

  public static func symbol(_ list: LibraryList) -> String {
    switch list {
    case .favorites: "heart.fill"
    case .videos: "play.fill"
    case .recentlyAdded: "clock.fill"
    case .recentlyTaken: "camera"
    case .archive: "archivebox"
    case .trash: "trash"
    }
  }

  /// What an empty one says: what lands in it and how, where that is not plain from its name.
  public static func empty(_ list: LibraryList) -> (symbol: String, title: StringKey, text: StringKey?) {
    switch list {
    case .favorites: (symbol(list), S.nothing_here_yet, S.no_favorites_message)
    case .archive: (symbol(list), S.library_archive_empty_title, S.library_archive_empty_text)
    case .trash: (symbol(list), S.library_trash_empty_title, S.library_trash_empty_text)
    case .videos, .recentlyAdded, .recentlyTaken: (symbol(list), S.nothing_here_yet, nil)
    }
  }

  static func name(_ album: DeviceAlbum, _ s: Strings) -> String {
    album.name.isEmpty ? s(S.on_this_device) : album.name
  }
}

/// The sections of what may be pinned, in their order. A page of its own (a list, the map, places…) is one of `pages`.
public enum PinGroup: Int, CaseIterable, Hashable, Sendable {
  case pages, albums, spaces, people, partners, device

  public init(_ route: Route) {
    switch route {
    case .album, .spaceAlbum: self = .albums
    case .space: self = .spaces
    case .person, .spacePerson: self = .people
    case .partner: self = .partners
    case .deviceAlbum: self = .device
    default: self = .pages
    }
  }

  public var title: StringKey {
    switch self {
    case .pages: S.collections
    case .albums: S.albums
    case .spaces: S.spaces
    case .people: S.people
    case .partners: S.partners
    case .device: S.on_this_device
    }
  }

  /// Those whose name holds `query` (any case and accents; blank is all), in sections in this order, each in the order given;
  /// a section with none is left out.
  public static func sections(_ candidates: [(Route, String)], matching query: String) -> [(PinGroup, [(Route, String)])] {
    let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
    let kept = query.isEmpty ? candidates : candidates.filter { $0.1.localizedStandardContains(query) }
    let grouped = Dictionary(grouping: kept) { PinGroup($0.0) }
    return allCases.compactMap { group in grouped[group].map { (group, $0) } }
  }
}
