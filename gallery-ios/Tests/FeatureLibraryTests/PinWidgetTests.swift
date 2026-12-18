import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureLibrary

/// A pin with a widget of its own on the Collections page (#1425), at its five sizes: what it draws, where its mosaic's photos
/// come from and how often they are read, and a pin whose page is gone.
@MainActor struct PinWidgetTests {
  // MARK: What it draws

  /// Given a tile, strip or small pin, then its cover, whatever its photos: it opens its page. A tile has no room for a count.
  @Test func aTileStripOrSmallPinIsItsCover() {
    for size in [WidgetSize.tile, .strip, .small] {
      for photos in [nil, 0, 3, 40] as [Int?] {
        #expect(PinContent.of(size, photos: photos, isOffline: false) == .cover, "\(size) \(String(describing: photos))")
      }
      #expect(PinContent.most(size) == 0, "\(size) reads no photos")
    }
    #expect(!PinContent.showsCount(.tile))
    for size in [WidgetSize.strip, .small, .medium, .large] { #expect(PinContent.showsCount(size), "\(size)") }
  }

  /// Given a medium pin, then a mosaic of at most five of its photos (one large and four small); a large one, of nine (3×3).
  @Test func mediumAndLargeAreAMosaicOfTheFirstPhotos() {
    #expect(PinContent.most(.medium) == 5)
    #expect(PinContent.most(.large) == 9)
    #expect(PinContent.of(.medium, photos: 40, isOffline: false) == .mosaic(5))
    #expect(PinContent.of(.large, photos: 40, isOffline: false) == .mosaic(9))
    #expect(PinContent.of(.medium, photos: 5, isOffline: false) == .mosaic(5))
  }

  /// Given fewer photos than the mosaic holds, then as many places as photos, which the card shares (`WidgetTiles`).
  @Test func fewerPhotosThanTheMosaicHoldsAreEachShown() {
    for n in 1...4 { #expect(PinContent.of(.medium, photos: n, isOffline: false) == .mosaic(n)) }
    for n in 1...8 { #expect(PinContent.of(.large, photos: n, isOffline: false) == .mosaic(n)) }
    // Medium: the first large, the others share the second half; alone, the first fills the card.
    #expect(PinContent.mediumBeside(1) == 0)
    #expect(PinContent.mediumBeside(3) == 2)
    #expect(PinContent.mediumBeside(5) == 4)
  }

  /// Given an empty album or list, or photos not read yet, or no server, then the cover alone: the card keeps its size.
  @Test func emptyLoadingOrOfflineIsTheCover() {
    for size in [WidgetSize.medium, .large] {
      #expect(PinContent.of(size, photos: 0, isOffline: false) == .cover, "empty")
      #expect(PinContent.of(size, photos: nil, isOffline: false) == .cover, "still read")
      #expect(PinContent.of(size, photos: 12, isOffline: true) == .cover, "offline")
    }
  }

  // MARK: Where the photos come from

  private final class Sources: @unchecked Sendable {
    var opened: [Route] = []
    /// Each `states()` asked of a source: a reader of the index.
    let readers = Count()
    var states: [Route: [TimelineState]] = [:]
    func source(_ route: Route) -> (any TimelineSource)? {
      if case .spacePerson = route { return nil }
      opened.append(route)
      return Source(states: states[route] ?? [.loading]) { [readers] in readers.add() }
    }
  }

  private final class Count: @unchecked Sendable {
    private let lock = NSLock()
    private var n = 0
    var value: Int { lock.withLock { n } }
    func add() { lock.withLock { n += 1 } }
  }

  private struct Source: TimelineSource {
    var list: [TimelineState]
    var read: @Sendable () -> Void = {}
    init(state: TimelineState) { list = [state] }
    init(states: [TimelineState], read: @escaping @Sendable () -> Void = {}) {
      list = states
      self.read = read
    }
    var scope: TimelineScope { .main(.both) }
    func states() -> AsyncStream<TimelineState> {
      read()
      return AsyncStream { for s in list { $0.yield(s) } }
    }
    func refresh() {}
  }

  private static func snapshot(_ n: Int) -> IndexSnapshot {
    let keys = (0..<Int64(n)).map { $0 + 100 }
    return IndexSnapshot(
      version: 1, keysLow: keys, days: keys.map { _ in 1 }, colors: keys.map { _ in 0 }, flags: keys.map { _ in 0 },
      sectionStarts: keys.isEmpty ? [] : [0])
  }

  private static let italy = Route.album(RemoteId(high: 1, low: 1))
  private static let gone = Route.album(RemoteId(high: 8, low: 8))

  private func model(_ sources: Sources, pins: [Route], layout: String? = nil, faces: Set<Route> = [italy]) -> LibraryModel {
    var s = LibraryServices(open: { _ in Source(state: .loading) }, strings: StringCatalog.shared.strings(.english))
    let saved = Pins.write(pins)
    s.pins = { saved }
    s.layout = { layout }
    s.photos = { sources.source($0) }
    s.faces = { route in
      faces.contains(route) ? PinFace("Italy", cover: RowKey(low: 9), color: 7, symbol: "rectangle.stack", count: 4) : nil
    }
    return LibraryModel(s)
  }

  private func reading(_ model: LibraryModel, _ route: Route, until done: @MainActor () -> Bool) async {
    let task = Task { await model.readPhotos(route) }
    for _ in 0..<200 where !done() { try? await Task.sleep(for: .milliseconds(5)) }
    task.cancel()
    await task.value
  }

  /// Given a pin's mosaic seen, then its photos come from its page's source, and are kept for the viewer.
  @Test func aMosaicReadsThePhotosOfItsPagesSource() async {
    let sources = Sources()
    sources.states[Self.italy] = [.ready(Self.snapshot(40))]
    let model = model(sources, pins: [Self.italy])
    #expect(model.pinPhotos(Self.italy) == nil, "nothing before it is seen")
    await reading(model, Self.italy) { model.pinPhotos(Self.italy) != nil }
    #expect(sources.opened == [Self.italy])
    #expect(model.pinPhotos(Self.italy)?.count == 40, "the whole list, for the viewer to swipe through")
  }

  /// Given a pin seen again (a redraw, or scrolled away and back), then its source is not opened again, and its photos are
  /// there at once.
  @Test func aPinSeenAgainDoesNotOpenItsSourceAgain() async {
    let sources = Sources()
    sources.states[Self.italy] = [.ready(Self.snapshot(4))]
    let model = model(sources, pins: [Self.italy])
    await reading(model, Self.italy) { model.pinPhotos(Self.italy) != nil }
    await reading(model, Self.italy) { true }
    await reading(model, Self.italy) { true }
    #expect(sources.opened == [Self.italy], "one source per pin, kept")
    #expect(model.pinPhotos(Self.italy)?.count == 4)
  }

  /// Given a pin's mosaic seen twice at once (the widget and its lifted copy while it is carried), then one reader of its
  /// index serves both, and the photos stay while either is seen.
  @Test func twoViewsOfAPinShareOneReader() async {
    let sources = Sources()
    sources.states[Self.italy] = [.ready(Self.snapshot(4))]
    let model = model(sources, pins: [Self.italy])
    let card = Task { await model.readPhotos(Self.italy) }
    let copy = Task { await model.readPhotos(Self.italy) }
    for _ in 0..<200 where model.pinPhotos(Self.italy) == nil { try? await Task.sleep(for: .milliseconds(5)) }
    try? await Task.sleep(for: .milliseconds(30))
    copy.cancel()
    await copy.value
    #expect(model.pinPhotos(Self.italy)?.count == 4, "the card still shows them")
    card.cancel()
    await card.value
    #expect(sources.readers.value == 1, "one reader for both")
    #expect(sources.opened == [Self.italy])
  }

  /// Given a pin whose mosaic was seen, when it is unpinned, then its photos and its source are let go of: pinned again, its
  /// source is opened anew.
  @Test func anUnpinnedPinsPhotosAreLetGo() async {
    let sources = Sources()
    sources.states[Self.italy] = [.ready(Self.snapshot(4))]
    let model = model(sources, pins: [Self.italy, .photoList(.favorites)])
    await reading(model, Self.italy) { model.pinPhotos(Self.italy) != nil }
    model.unpin(Self.italy)
    #expect(model.pinPhotos(Self.italy) == nil, "let go of")
    model.pin(Self.italy)
    await reading(model, Self.italy) { model.pinPhotos(Self.italy) != nil }
    #expect(sources.opened == [Self.italy, Self.italy], "opened anew")
  }

  /// Given the Favorites section drawn as a mosaic (a list read like a pin's page, pinned or not), then its photos are kept
  /// while pins change.
  @Test func aQuickListsPhotosStayWhilePinsChange() async {
    let sources = Sources()
    let favorites = Route.photoList(.favorites)
    sources.states[favorites] = [.ready(Self.snapshot(3))]
    let model = model(sources, pins: [Self.italy])
    await reading(model, favorites) { model.pinPhotos(favorites) != nil }
    model.unpin(Self.italy)
    #expect(model.pinPhotos(favorites)?.count == 3)
  }

  /// Given a pin whose page has no photos here (a space's person), then nothing is opened and the cover stands.
  @Test func aPinWithoutASourceStaysItsCover() async {
    let sources = Sources()
    let person = Route.spacePerson(RemoteId(high: 2, low: 2), space: RemoteId(high: 3, low: 3))
    let model = model(sources, pins: [person])
    await reading(model, person) { true }
    #expect(model.pinPhotos(person) == nil)
  }

  /// Given an index that cannot be read any more, then the cover stands again, not the photos read before it failed.
  @Test func aFailedIndexIsTheCover() async {
    let sources = Sources()
    sources.states[Self.italy] = [.ready(Self.snapshot(4)), .failed]
    let model = model(sources, pins: [Self.italy])
    var seen = false
    await reading(model, Self.italy) {
      if model.pinPhotos(Self.italy) != nil { seen = true }
      return seen && model.pinPhotos(Self.italy) == nil
    }
    #expect(sources.opened == [Self.italy])
    #expect(model.pinPhotos(Self.italy) == nil)
  }

  /// A count is what the pin's face says (an album's photos), else what its photos say once read.
  @Test func theCountIsTheFacesElseThePhotos() async {
    let sources = Sources()
    let model = model(sources, pins: [Self.italy])
    #expect(model.pinCount(Self.italy) == 4)
    let videos = Route.photoList(.videos)
    #expect(model.pinCount(videos) == nil, "a list still read")
  }

  // MARK: A pin whose page is gone

  private static func layout(_ widgets: [(Route, WidgetSize)]) -> String {
    let pins = Pins.write(widgets.map(\.0))
    var layout = CollectionsLayout.read(nil, pins: pins)
    let c = CollectionsContext(pins: pins, hasSpaces: true, untouchedShown: { _ in true })
    for (i, (_, size)) in widgets.enumerated() { layout.place(pins[i], at: 1 + i, size: size, c) }
    return layout.text
  }

  /// Given a pin widget whose page is gone (a deleted album) or not known here, then it is not drawn and leaves no gap, and
  /// its entry keeps its place; once its page is known again, it is drawn where it was.
  @Test func aPinWidgetWhosePageIsGoneIsNotDrawnAndKeepsItsPlace() {
    let stored = Self.layout([(Self.gone, .medium), (Self.italy, .small)])
    let model = model(Sources(), pins: [Self.gone, Self.italy], layout: stored)
    let drawn = model.layout.drawn(model.layoutContext).map(\.id.rawValue)
    #expect(!drawn.contains("pin:" + Pins.write([Self.gone])[0]), "not drawn")
    #expect(drawn.contains("pin:" + Pins.write([Self.italy])[0]))
    #expect(model.layout.grid.widgets.contains { $0.id == "pin:" + Pins.write([Self.gone])[0] }, "kept")
    #expect(model.rowPins.isEmpty, "not in the row either: it has a widget")
    let back = self.model(Sources(), pins: [Self.gone, Self.italy], layout: stored, faces: [Self.italy, Self.gone])
    #expect(back.layout.drawn(back.layoutContext).map(\.id.rawValue) == drawn.prefix(1) + ["pin:" + Pins.write([Self.gone])[0]] + drawn.dropFirst(1))
  }

  /// Given the layout model alone, a pin the page says is not shown is neither drawn nor listed in Hidden.
  @Test func theContextHidesAPinItsPageDoesNotShow() {
    let pins = ["P1", "P2"]
    var layout = CollectionsLayout.read(nil, pins: pins)
    let all = CollectionsContext(pins: pins, hasSpaces: true, untouchedShown: { _ in true })
    layout.place("P1", at: 0, size: .medium, all)
    let some = CollectionsContext(pins: pins, hasSpaces: true, untouchedShown: { _ in true }, pinShown: { $0 != "P1" })
    #expect(layout.drawn(all).first?.id == .pin("P1"))
    #expect(!layout.drawn(some).contains { $0.id == .pin("P1") })
    #expect(layout.grid.widgets.first?.id == "pin:P1", "kept first")
  }
}
