import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureLibrary

/// The Library's model: counts and covers of its lists, the pinned row and the trash, as Android's `LibraryPageTest` and
/// `SummaryTest` and Flutter's trash page.
@MainActor struct LibraryModelTests {
  private final class Lists: Sendable {
    let states = Mutex<[LibraryList: TimelineState]>([:])
    func source(_ list: LibraryList) -> any TimelineSource { Source(state: states.withLock { $0[list] } ?? .loading) }
  }

  private struct Source: TimelineSource {
    let state: TimelineState
    var scope: TimelineScope { .main(.both) }
    func states() -> AsyncStream<TimelineState> {
      AsyncStream { $0.yield(state) }
    }
    func refresh() {}
  }

  private final class Trash: LibraryTrash, @unchecked Sendable {
    var refuses = false
    var calls: [String] = []
    func empty() async throws -> Int {
      calls.append("empty")
      if refuses { throw AppError.forbidden }
      return 3
    }
    func restoreAll() async throws -> Int {
      calls.append("restore")
      if refuses { throw AppError.forbidden }
      return 2
    }
  }

  private final class Box {
    var pins: [String]?
    var layout: String?
    var said: [String] = []
    var changed = 0
    var offline = false
    var readOnly = false
    var capabilities = Capabilities([.trash], loaded: true)
  }

  private static func snapshot(_ keys: [Int64], color: UInt32 = 0xFF11_2233) -> IndexSnapshot {
    IndexSnapshot(
      version: 1, keysLow: keys, days: keys.map { _ in 1 }, colors: keys.map { _ in color }, flags: keys.map { _ in 0 },
      sectionStarts: keys.isEmpty ? [] : [0])
  }

  private let strings = StringCatalog.shared.strings(.english)

  private func model(_ lists: Lists = Lists(), _ box: Box = Box(), trash: Trash? = Trash(), albums: [DeviceAlbum] = []) -> LibraryModel {
    var s = LibraryServices(open: { lists.source($0) }, strings: strings)
    s.pins = { box.pins }
    s.setPins = { box.pins = $0 }
    s.layout = { box.layout }
    s.setLayout = { box.layout = $0 }
    s.capabilities = { box.capabilities }
    s.isOffline = { box.offline }
    s.isReadOnly = { box.readOnly }
    s.trash = trash
    s.say = { box.said.append($0) }
    s.changed = { box.changed += 1 }
    s.deviceAlbums = { AsyncThrowingStream { $0.yield(albums); $0.finish() } }
    s.partners = { [Partner(SharingUser(id: RemoteId(high: 5, low: 5), name: "Pat", email: "pat@x", avatarColor: "primary"), inTimeline: true)] }
    s.faces = { route in route == .album(RemoteId(high: 1, low: 1)) ? PinFace("Italy", cover: RowKey(low: 9), color: 7, symbol: "rectangle.stack") : nil }
    s.candidates = { [(.album(RemoteId(high: 1, low: 1)), "Italy")] }
    return LibraryModel(s)
  }

  private func running(_ model: LibraryModel, until done: @MainActor () -> Bool) async {
    let task = Task { await model.run() }
    for _ in 0..<200 where !done() { try? await Task.sleep(for: .milliseconds(5)) }
    task.cancel()
    await task.value
  }

  /// An empty trash or archive says what lands there and how, not only that nothing is there.
  @Test func anEmptyTrashOrArchiveSaysWhatLandsThereAndHow() throws {
    for tag in ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      let words = StringCatalog.shared.strings(AppLocale(tag))
      for list in [LibraryList.trash, .archive] {
        let empty = LibraryModel.empty(list)
        let text = try #require(empty.text.map { words($0) }, "\(list) says only its title")
        #expect(!text.isEmpty && words(empty.title) != words(S.nothing_here_yet), "\(tag) \(list)")
      }
    }
    let english = StringCatalog.shared.strings(.english)
    #expect(english(try #require(LibraryModel.empty(.trash).text)).contains("delete"))
    #expect(english(try #require(LibraryModel.empty(.archive).text)).contains("archive"))
  }

  @Test func aSummaryIsTheCountAndTheFirstPhotoAndNothingWhileRead() {
    #expect(ListSummary(.loading) == nil)
    #expect(ListSummary(.failed) == .empty)
    #expect(ListSummary(.ready(Self.snapshot([]))) == .empty)
    let summary = ListSummary(.ready(Self.snapshot([7, 8, 9])))
    #expect(summary == ListSummary(count: 3, cover: RowKey(low: 7), color: 0x11_2233))
  }

  @Test func everyListIsReadWhileTheLibraryIsSeen() async {
    let lists = Lists()
    lists.states.withLock {
      $0[.favorites] = .ready(Self.snapshot([4, 5]))
      $0[.videos] = .ready(Self.snapshot([]))
      $0[.trash] = .failed
    }
    let model = model(lists)
    await running(model) { model.summary(.favorites) != nil && model.summary(.trash) != nil && model.deviceAlbums != nil }
    #expect(model.summary(.favorites)?.count == 2)
    #expect(model.summary(.videos) == .empty)
    #expect(model.summary(.trash) == .empty, "an index that cannot be read is said as empty")
    #expect(model.summary(.archive) == nil, "still read")
    #expect(model.partners.map(\.user.name) == ["Pat"])
  }

  /// Recents first, then by name; an empty album is not listed.
  @Test func thePhotoLibrarysAlbumsWithPhotos() {
    let albums = [
      DeviceAlbum(id: "b", name: "beach", kind: .user, count: 2), DeviceAlbum(id: "e", name: "Empty", kind: .user, count: 0),
      DeviceAlbum(id: "a", name: "Alps", kind: .user, count: 1), DeviceAlbum(id: "r", name: "Recents", kind: .library, count: 9),
    ]
    #expect(LibraryModel.shown(albums).map(\.id) == ["r", "a", "b"])
  }

  /// The trash is there where the server keeps one; unknown is absent.
  @Test func theTrashOnlyWhereTheServerKeepsOne() {
    let box = Box()
    box.capabilities = .unknown
    let model = model(Lists(), box)
    #expect(!model.isOffered(.trash) && model.isOffered(.archive))
    #expect(model.face(.photoList(.trash)) == nil)
    #expect(!model.candidates.contains { $0.0 == .photoList(.trash) })
  }

  @Test func pinsAreKeptInTheSettingsAndAFaceComesFromWhoeverOwnsThePage() async {
    let box = Box()
    let model = model(Lists(), box)
    #expect(model.pins == [.photoList(.favorites)])
    let italy = Route.album(RemoteId(high: 1, low: 1))
    #expect(model.candidates.map(\.1).contains("Italy"))
    model.pin(italy)
    #expect(model.pins == [.photoList(.favorites), italy])
    #expect(Pins.read(box.pins) == model.pins)
    #expect(model.face(italy) == PinFace("Italy", cover: RowKey(low: 9), color: 7, symbol: "rectangle.stack"))
    #expect(!model.candidates.contains { $0.0 == italy })
    model.step(italy, -1)
    #expect(model.pins == [italy, .photoList(.favorites)])
    model.unpin(.photoList(.favorites))
    #expect(Pins.read(box.pins) == [italy])
  }

  @Test func theSheetGroupsTheLibrarysPagesBeforeAlbumsAndSearchesTheirNames() {
    let model = model()
    let sections = model.candidates(matching: "")
    #expect(sections.map(\.0) == [.pages, .albums])
    #expect(!sections[0].1.contains { $0.0 == .photoList(.favorites) }, "a pinned page is not offered again")
    #expect(model.candidates(matching: "ITAL").map(\.0) == [.albums])
    #expect(model.candidates(matching: "nowhere").isEmpty)
  }

  /// A pin of a page that is gone is not shown, and keeps its place.
  @Test func aPinWhosePageIsGoneIsHiddenAndKept() {
    let box = Box()
    let gone = Route.album(RemoteId(high: 8, low: 8))
    box.pins = Pins.write([gone, .photoList(.videos)])
    let model = model(Lists(), box)
    #expect(model.shownPins.map(\.0) == [.photoList(.videos)])
    #expect(model.pins == [gone, .photoList(.videos)])
  }

  /// The Pinned row draws the pins without a widget of their own, in `libraryPins`' order; the untouched page has all of them.
  @Test func theRowHoldsThePinsWithoutAWidgetOfTheirOwn() {
    let box = Box()
    let italy = Route.album(RemoteId(high: 1, low: 1))
    box.pins = Pins.write([.photoList(.favorites), italy, .photoList(.videos)])
    #expect(model(Lists(), box).rowPins.map(\.0) == [.photoList(.favorites), italy, .photoList(.videos)])
    var layout = CollectionsLayout.read(nil, pins: box.pins!)
    let context = CollectionsContext(pins: box.pins!, hasSpaces: true, untouchedShown: { _ in true })
    layout.place(Pins.write([italy])[0], at: 0, context)
    box.layout = layout.text
    let model = model(Lists(), box)
    #expect(model.rowPins.map(\.0) == [.photoList(.favorites), .photoList(.videos)])
    #expect(model.shownPins.map(\.0) == [.photoList(.favorites), italy, .photoList(.videos)], "still pinned")
  }

  /// Given pins another version of the app wrote that this one cannot read, when a pin is added, moved or removed, then they
  /// stay in `libraryPins`, each after the pin it followed; a pin this app reads keeps the text it was stored as, so a widget
  /// of the layout that names it still finds it.
  @Test func pinsThisAppCannotReadAreKeptAsTheyWere() {
    let box = Box()
    let favorites = Pins.write([.photoList(.favorites)])[0]
    // The same pin as an older app wrote it: other spacing, the same route.
    let spaced = favorites.replacingOccurrences(of: ":", with: ": ")
    let newer = #"{"futurePage":{"_0":"x"}}"#, newest = #"{"otherPage":{}}"#
    box.pins = [newer, spaced, newest]
    let model = model(Lists(), box)
    #expect(model.pins == [.photoList(.favorites)])
    #expect(model.layoutContext.pins == [spaced], "the text it was stored as")
    model.pin(.photoList(.videos))
    #expect(box.pins == [newer, spaced, newest, Pins.write([.photoList(.videos)])[0]])
    model.step(.photoList(.videos), -1)
    #expect(box.pins == [newer, Pins.write([.photoList(.videos)])[0], spaced, newest])
    model.unpin(.photoList(.favorites))
    #expect(box.pins == [newer, Pins.write([.photoList(.videos)])[0], newest], "what followed it follows the pin before it")
  }

  /// Given pins whose pages are all gone (a deleted album) and none with a widget of its own, then the Pinned row is still
  /// drawn out of edit mode, with its "+", as before #1425; only once every pin has a widget of its own is it left out.
  @Test func theRowStaysForItsPlusWhenNoPinOfItCanBeShown() {
    let box = Box()
    let gone = Route.album(RemoteId(high: 8, low: 8)), italy = Route.album(RemoteId(high: 1, low: 1))
    box.pins = Pins.write([gone])
    #expect(model(Lists(), box).rowPins.isEmpty, "nothing of the row can be shown")
    #expect(model(Lists(), box).drawsPinnedRow(isEditing: false), "the row and its + stay")
    box.readOnly = true
    #expect(!model(Lists(), box).drawsPinnedRow(isEditing: false), "read-only: no + to show")
    box.readOnly = false
    box.pins = Pins.write([italy])
    var layout = CollectionsLayout.read(nil, pins: box.pins!)
    layout.place(box.pins![0], at: 0, CollectionsContext(pins: box.pins!, hasSpaces: true, untouchedShown: { _ in true }))
    box.layout = layout.text
    #expect(!model(Lists(), box).drawsPinnedRow(isEditing: false), "every pin on the page: no row")
    #expect(model(Lists(), box).drawsPinnedRow(isEditing: true), "in edit mode, where pins are dropped")
    box.pins = []
    box.layout = nil
    #expect(model(Lists(), box).drawsPinnedRow(isEditing: false), "no pins: the + as today")
  }

  @Test func theTrashIsEmptiedAndRestoredByTheServerAndSaysSoOnlyAfter() async {
    let box = Box(), trash = Trash()
    let model = model(Lists(), box, trash: trash)
    #expect(await model.run(.empty))
    #expect(await model.run(.restoreAll))
    #expect(trash.calls == ["empty", "restore"])
    #expect(box.said == [strings(S.assets_permanently_deleted_count, ["count": .number(3)]), strings(S.assets_restored_count, ["count": .number(2)])])
    #expect(box.changed == 2)
  }

  @Test func aRefusedTrashSaysSoAndChangesNothing() async {
    let box = Box(), trash = Trash()
    trash.refuses = true
    let model = model(Lists(), box, trash: trash)
    #expect(await model.run(.empty) == false)
    #expect(box.said == [strings(S.scaffold_body_error_occurred)] && box.changed == 0)
  }

  /// Offline and read-only, nothing is asked of the server.
  @Test func offlineOrReadOnlyTheTrashIsNotTouched() async {
    let box = Box(), trash = Trash()
    let model = model(Lists(), box, trash: trash)
    box.offline = true
    #expect(await model.run(.empty) == false)
    box.offline = false
    box.readOnly = true
    #expect(await model.run(.restoreAll) == false)
    #expect(trash.calls.isEmpty && box.said.isEmpty)
  }
}
