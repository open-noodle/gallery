import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureLibrary

/// `libraryLayout` end to end: kept in the app's settings as JSON, per account as the pins are, read into the Collections
/// layout, changed, and written back, as `App/LibraryWiring.swift` binds them.
@MainActor struct CollectionsLayoutStorageTests {
  final class Store: SettingsStore {
    private let text: Mutex<String?>
    init(_ text: String? = nil) { self.text = Mutex(text) }
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  private struct Source: TimelineSource {
    var scope: TimelineScope { .main(.both) }
    func states() -> AsyncStream<TimelineState> { AsyncStream { $0.finish() } }
    func refresh() {}
  }

  private static let today = CollectionsLayoutTests.today

  /// The Library's model over the app's settings for `owner`, bound as the app binds it.
  private func model(_ settings: AppSettingsPort, owner: String, spaces: Bool = true) -> LibraryModel {
    var s = LibraryServices(open: { _ in Source() }, strings: StringCatalog.shared.strings(.english))
    s.pins = { settings.value.pins(of: owner) }
    s.setPins = { pins in settings.change { $0.libraryPins = pins; $0.libraryPinsOf = owner } }
    s.layout = { settings.value.libraryLayout(of: owner) }
    s.setLayout = { text in settings.change { $0.libraryLayout = text; $0.libraryLayoutOf = owner } }
    s.capabilities = { Capabilities(spaces ? [.sharedSpaces] : [], loaded: true) }
    // Every album is known, as the albums feature knows them: a pin whose page is not known is not drawn.
    s.faces = { if case .album = $0 { PinFace("Album", symbol: "rectangle.stack") } else { nil } }
    return LibraryModel(s)
  }

  private static func album(_ n: UInt64) -> Route { .album(RemoteId(high: 9, low: n)) }

  /// Given settings saved as JSON, when the layout is read, changed and written back, and the settings are read again from
  /// the store, then the same layout comes back.
  @Test func aLayoutSurvivesARestart() throws {
    let store = Store()
    var settings = AppSettingsPort(store)
    let pins = Pins.write([.photoList(.favorites), Self.album(1)])
    settings.change { $0.libraryPins = pins; $0.libraryPinsOf = "alice" }
    let c = CollectionsLayoutTests.context(pins: pins)
    var layout = CollectionsLayout.read(settings.value.libraryLayout(of: "alice"), pins: pins)
    layout.place(pins[1], at: 1, c)
    layout.resize(.pin(pins[1]), to: .medium, c)
    layout.hide(.section(.places), c)
    layout.move(.section(.people), to: 0, c)
    settings.change { $0.libraryLayout = layout.toStore; $0.libraryLayoutOf = "alice" }

    settings = AppSettingsPort(store)
    let read = CollectionsLayout.read(settings.value.libraryLayout(of: "alice"), pins: settings.value.pins(of: "alice") ?? [])
    #expect(read.grid.widgets == layout.grid.widgets && read.grid.hidden == layout.grid.hidden && read.touched == layout.touched)
    #expect(CollectionsLayoutTests.drawn(read, c) == CollectionsLayoutTests.drawn(layout, c))
    #expect(CollectionsLayoutTests.drawn(read, c).prefix(3) == ["people:medium", "pinned:row", "pin:\(pins[1]):medium"])
    #expect(read.hiddenIds(c) == [.section(.places)])
    #expect(read.rowPins(c) == [pins[0]])
  }

  /// Given the settings of today's app, twelve pins and no `libraryLayout`, then the page is today's: the Pinned row holds
  /// all twelve in their order, the sections follow in today's order, and nothing is written.
  @Test func twelvePinsAndNoLayoutReadAsTodaysPage() {
    let store = Store(), settings = AppSettingsPort(store)
    let routes = [Route.photoList(.favorites)] + (1...11).map { Self.album(UInt64($0)) }
    settings.change { $0.libraryPins = Pins.write(routes); $0.libraryPinsOf = "alice" }
    let before = store.read()
    let model = model(AppSettingsPort(store), owner: "alice")
    #expect(model.pins == routes)
    #expect(model.layout.rowPins(model.layoutContext) == Pins.write(routes))
    #expect(CollectionsLayoutTests.drawn(model.layout, model.layoutContext) == Self.today)
    #expect(model.layout.toStore == nil)
    #expect(store.read() == before, "reading writes nothing")
  }

  /// Given alice arranged her page, when bob signs in on this device, then bob has the untouched page, and his first change
  /// is his own.
  @Test func anotherAccountHasTheUntouchedPage() {
    let store = Store(), settings = AppSettingsPort(store)
    let alice = model(settings, owner: "alice")
    var mine = alice.layout
    mine.hide(.section(.people), alice.layoutContext)
    alice.setLayout(mine)
    #expect(settings.value.libraryLayoutOf == "alice")

    let bob = model(settings, owner: "bob")
    #expect(CollectionsLayoutTests.drawn(bob.layout, bob.layoutContext) == Self.today)
    #expect(bob.layout.hiddenIds(bob.layoutContext).isEmpty)
    #expect(CollectionsLayoutTests.drawn(model(settings, owner: "alice").layout, alice.layoutContext).count == 8)
  }

  /// Given a pin with a widget, when it is unpinned through the model, then both the pin and the widget are gone from the
  /// settings; given the Pinned row hidden, a new pin is kept as a tile at the start of the page.
  @Test func pinningAndUnpinningKeepTheLayoutInStep() {
    let store = Store(), settings = AppSettingsPort(store)
    let model = model(settings, owner: "alice")
    let italy = Self.album(1)
    model.pin(italy)
    let text = Pins.write([italy])[0]
    var layout = model.layout
    layout.place(text, at: 1, model.layoutContext)
    model.setLayout(layout)
    #expect(settings.value.libraryLayout?.contains("pin:") == true)

    model.unpin(italy)
    #expect(model.pins == [.photoList(.favorites)])
    #expect(settings.value.libraryLayout?.contains("pin:") == false)

    layout = model.layout
    layout.hide(.section(.pinned), model.layoutContext)
    model.setLayout(layout)
    model.pin(Self.album(2))
    let stored = CollectionsLayout.read(settings.value.libraryLayout(of: "alice"), pins: settings.value.pins(of: "alice") ?? [])
    #expect(CollectionsLayoutTests.drawn(stored, model.layoutContext).first == "pin:\(Pins.write([Self.album(2)])[0]):tile")
  }
}

