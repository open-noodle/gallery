import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureLibrary

/// Edit mode of the Collections page (#1425): the widget grid's editor over `CollectionsLayout`, and the pins' moves between
/// the Pinned row and the page. Each change is saved at once (`libraryLayout`, and `libraryPins` where the pins change) and
/// is one step of the page's undo, layout and pins together.
@MainActor struct CollectionsEditingTests {
  private final class Box {
    var pins: [String]?
    var layout: String?
    var readOnly = false
    var layoutWrites = 0
    var pinWrites = 0
  }

  private struct Source: TimelineSource {
    var scope: TimelineScope { .main(.both) }
    func states() -> AsyncStream<TimelineState> { AsyncStream { $0.finish() } }
    func refresh() {}
  }

  private static let italy = Route.album(RemoteId(high: 1, low: 1))
  private static let rome = Route.album(RemoteId(high: 1, low: 2))
  private static let favorites = Route.photoList(.favorites)
  private static func text(_ route: Route) -> String { Pins.write([route])[0] }

  /// The page over `box`, every album known, the bar without Albums and Spaces, with an undo manager that groups each change
  /// by itself (as `LayoutEditorTests`).
  private func editing(_ box: Box = Box(), pins: [Route] = [favorites, italy, rome]) -> (CollectionsEditing, UndoManager) {
    if box.pins == nil { box.pins = Pins.write(pins) }
    var s = LibraryServices(open: { _ in Source() }, strings: StringCatalog.shared.strings(.english))
    s.pins = { box.pins }
    s.setPins = { box.pins = $0; box.pinWrites += 1 }
    s.layout = { box.layout }
    s.setLayout = { box.layout = $0; box.layoutWrites += 1 }
    s.isReadOnly = { box.readOnly }
    s.capabilities = { Capabilities([.sharedSpaces], loaded: true) }
    s.faces = { if case .album = $0 { PinFace("Album", symbol: "rectangle.stack") } else { nil } }
    let editing = CollectionsEditing(LibraryModel(s))
    let undo = UndoManager()
    undo.groupsByEvent = false
    editing.editor.undo = undo
    editing.sync()
    return (editing, undo)
  }

  private func drawn(_ e: CollectionsEditing) -> [String] {
    e.model.layout.drawn(e.model.layoutContext).map { "\($0.id.rawValue):\($0.size.rawValue)" }
  }

  private func row(_ e: CollectionsEditing) -> [Route] { e.model.rowPins.map(\.0) }

  /// Given the untouched page, when a section is hidden in edit mode, then it is saved at once, and undo brings the page and
  /// what is stored back; redo hides it again.
  @Test func aChangeIsSavedAndUndone() {
    let box = Box()
    let (e, undo) = editing(box)
    e.editor.hide(.section(.places))
    #expect(!drawn(e).contains("places:medium"))
    #expect(CollectionsLayout.read(box.layout, pins: box.pins!).hiddenIds(e.model.layoutContext) == [.section(.places)])
    undo.undo()
    #expect(drawn(e).contains("places:medium"))
    #expect(CollectionsLayout.read(box.layout, pins: box.pins!).hiddenIds(e.model.layoutContext).isEmpty)
    undo.redo()
    #expect(!drawn(e).contains("places:medium"))
  }

  /// Given a pin of the row carried onto the grid, when it is dropped where the gap stood (after Albums), then it is a tile
  /// widget there and has left the row; libraryPins is unchanged. One undo puts it back in the row.
  @Test func aPinDroppedOnTheGridBecomesATileWhereTheGapWas() {
    let box = Box()
    let (e, undo) = editing(box)
    let pin = GridEntry(CollectionsWidgetID.pin(Self.text(Self.favorites)), .tile)
    var order = e.model.layout.drawn(e.model.layoutContext)
    order.insert(pin, at: 2)
    e.drop(order)
    #expect(drawn(e)[2] == "pin:\(Self.text(Self.favorites)):tile")
    #expect(row(e) == [Self.italy, Self.rome])
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome], "still pinned, in its place")
    undo.undo()
    #expect(row(e) == [Self.favorites, Self.italy, Self.rome])
    #expect(!drawn(e).contains { $0.hasPrefix("pin:") })
  }

  /// Given "Place on page" on a pin of the row, then it lands as a tile just after the Pinned row.
  @Test func placeOnPageLandsAfterTheRow() {
    let (e, _) = editing()
    e.place(Self.text(Self.italy))
    let drawn = drawn(e)
    let at = drawn.firstIndex(of: "pinned:row")!
    #expect(drawn[at + 1] == "pin:\(Self.text(Self.italy)):tile")
    #expect(row(e) == [Self.favorites, Self.rome])
  }

  /// Given a pin widget, when it is put back in the row at the row's first place, then its widget is gone and the pin stands
  /// first in the row and in libraryPins. One undo brings back both the widget and the pins' order.
  @Test func aPinPutBackStandsInTheRowWhereItWasDropped() {
    let box = Box()
    let (e, undo) = editing(box)
    e.place(Self.text(Self.rome))
    e.putBack(Self.text(Self.rome), at: 0)
    #expect(row(e) == [Self.rome, Self.favorites, Self.italy])
    #expect(Pins.read(box.pins) == [Self.rome, Self.favorites, Self.italy])
    #expect(!drawn(e).contains { $0.hasPrefix("pin:") })
    undo.undo()
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome], "the pins' order back")
    #expect(drawn(e).contains("pin:\(Self.text(Self.rome)):tile"), "and the widget")
  }

  /// Given a pin of the row dragged along it, then libraryPins is reordered to where it was dropped; past the end, last.
  @Test func aPinMovedAlongTheRowReordersThePins() {
    let box = Box()
    let (e, undo) = editing(box)
    e.moveInRow(Self.text(Self.rome), to: 0)
    #expect(Pins.read(box.pins) == [Self.rome, Self.favorites, Self.italy])
    e.moveInRow(Self.text(Self.rome), to: 9)
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome])
    undo.undo()
    #expect(Pins.read(box.pins) == [Self.rome, Self.favorites, Self.italy])
    // VoiceOver's moves in the row: one place among those drawn.
    e.rowStep(Self.text(Self.favorites), by: -1)
    #expect(Pins.read(box.pins) == [Self.favorites, Self.rome, Self.italy])
  }

  /// Given − on a pin widget, then the pin is unpinned: gone from libraryPins and from the layout. Undo pins it again, its
  /// widget where it was.
  @Test func minusOnAPinWidgetUnpins() {
    let box = Box()
    let (e, undo) = editing(box)
    e.place(Self.text(Self.italy))
    e.unpin(Self.text(Self.italy))
    #expect(Pins.read(box.pins) == [Self.favorites, Self.rome])
    #expect(!(box.layout ?? "").contains("pin:"))
    undo.undo()
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome])
    #expect(drawn(e).contains("pin:\(Self.text(Self.italy)):tile"))
  }

  /// Given pins placed, sections hidden and resized, when Reset is confirmed, then today's page: every section at its default
  /// size in its order, nothing hidden or touched, every pin back in the row and none unpinned.
  @Test func resetBringsTodaysPageBackWithEveryPinInTheRow() {
    let box = Box()
    let (e, _) = editing(box)
    e.place(Self.text(Self.favorites))
    e.editor.hide(.section(.places))
    e.editor.resize(.section(.albums), to: .small)
    e.editor.reset()
    #expect(drawn(e) == CollectionsLayout.defaults.drawn(e.model.layoutContext).map { "\($0.id.rawValue):\($0.size.rawValue)" })
    #expect(e.model.layout.touched.isEmpty)
    #expect(e.model.layout.grid.hidden.isEmpty)
    #expect(row(e) == [Self.favorites, Self.italy, Self.rome])
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome])
  }

  /// Given a change that changes nothing (Places to its own size, a pin to the place it has), then nothing is saved and undo
  /// has nothing to do.
  @Test func nothingThatChangesNothingIsSaved() {
    let box = Box()
    let (e, undo) = editing(box)
    e.editor.resize(.section(.places), to: .medium)
    e.moveInRow(Self.text(Self.favorites), to: 0)
    #expect(box.layoutWrites == 0 && box.pinWrites == 0)
    #expect(!undo.canUndo)
  }

  /// Given read-only mode, then edit mode does not start; turned on while editing, edit mode ends.
  @Test func readOnlyHasNoEditMode() {
    let box = Box()
    let (e, _) = editing(box)
    box.readOnly = true
    e.enter()
    #expect(!e.isEditing && !e.canEdit)
    box.readOnly = false
    e.enter()
    #expect(e.isEditing)
    box.readOnly = true
    e.sync()
    #expect(!e.isEditing)
  }

  /// Given a layout the page changed itself (pinning while the row is hidden), then the editor goes on from it and saves
  /// nothing for it.
  @Test func theEditorFollowsWhatThePageChanged() {
    let box = Box()
    let (e, undo) = editing(box)
    e.editor.hide(.section(.pinned))
    let writes = box.layoutWrites
    e.model.pin(.photoList(.videos))
    e.sync()
    #expect(e.editor.layout.isSameArrangement(as: e.model.layout))
    #expect(drawn(e).first == "pin:\(Self.text(.photoList(.videos))):tile")
    #expect(box.layoutWrites == writes + 1, "the model's own write, not the editor's")
    undo.undo()
    #expect(!e.model.layout.grid.hidden.contains("pinned"))
  }

  /// Given "+ Add" in edit mode, when a page is pinned, then it is one step of the page's undo: undone, it is unpinned, and
  /// with the Pinned row hidden its tile leaves the page too; redone, it is back.
  @Test func addingInEditModeIsUndone() {
    let box = Box()
    let (e, undo) = editing(box)
    e.add(.photoList(.videos))
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome, .photoList(.videos)])
    undo.undo()
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome])
    undo.redo()
    #expect(Pins.read(box.pins).last == .photoList(.videos))

    let hidden = Box()
    let (h, hiddenUndo) = editing(hidden)
    h.editor.hide(.section(.pinned))
    h.add(.photoList(.videos))
    #expect(drawn(h).first == "pin:\(Self.text(.photoList(.videos))):tile", "never out of sight")
    hiddenUndo.undo()
    #expect(Pins.read(hidden.pins) == [Self.favorites, Self.italy, Self.rome])
    #expect(!drawn(h).contains { $0.hasPrefix("pin:") }, "its tile gone with it")
    #expect(h.model.layout.grid.hidden.contains("pinned"), "the row still hidden")
  }

  /// Given the Pinned row hidden, then a pin widget is not put back in it, where it would be out of sight: it stays on the
  /// page, and the page does not offer it.
  @Test func aPinIsNotPutBackInAHiddenRow() {
    let box = Box()
    let (e, _) = editing(box)
    e.place(Self.text(Self.italy))
    e.editor.hide(.section(.pinned))
    #expect(!e.canPutBack)
    e.putBack(Self.text(Self.italy))
    #expect(drawn(e).contains("pin:\(Self.text(Self.italy)):tile"), "still on the page")
    #expect(Pins.read(box.pins) == [Self.favorites, Self.italy, Self.rome])
  }

  /// Given the row drawing Favorites and Rome (Italy's page not known yet, so not drawn), when a pin is let go of over the row,
  /// then it goes before the first drawn pin right of the finger, and an undrawn pin keeps its place among the others; right
  /// of every card, at the end.
  @Test func aDropOnTheRowGoesBeforeTheNextDrawnPin() {
    let (e, _) = editing()
    let fav = Self.text(Self.favorites), italy = Self.text(Self.italy), rome = Self.text(Self.rome)
    e.rowCards = [fav: CGRect(x: 0, y: 0, width: 90, height: 90), rome: CGRect(x: 100, y: 0, width: 90, height: 90)]
    #expect(e.rowIndex(at: 20, without: "x") == 0, "left of Favorites")
    #expect(e.rowIndex(at: 120, without: "x") == 2, "between Favorites and Rome: after Italy, which is not drawn")
    #expect(e.rowIndex(at: 400, without: "x") == 3, "right of every card")
    #expect(e.rowIndex(at: 120, without: fav) == 1, "Favorites carried: before Rome among Italy and Rome")
    _ = italy
  }
}
