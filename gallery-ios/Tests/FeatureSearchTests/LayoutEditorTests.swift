import CoreAPI
import CoreModel
@testable import FeatureSearch
import Foundation
import Synchronization
import Testing

/// Edit mode's changes (search spec 6.6 "Edit mode", "Kept"): each one is saved at once as `searchLayout`, and is one step of
/// the page's undo manager (shake, or three-finger swipe).
@MainActor struct LayoutEditorTests {
  final class Store: SettingsStore {
    private let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  /// An editor over settings kept in `store`, as the app wires it, with an undo manager that groups each change by itself.
  private func editor(_ settings: AppSettingsPort) -> (LayoutEditor, UndoManager) {
    let undo = UndoManager()
    undo.groupsByEvent = false
    let editor = LayoutEditor(SearchLayout.read(settings.value.searchLayout)) { layout in
      settings.change { $0.searchLayout = layout.toStore }
    }
    editor.undo = undo
    return (editor, undo)
  }

  private func drawn(_ e: LayoutEditor) -> [String] { e.layout.drawn { _ in true }.map { "\($0.id.rawValue):\($0.size.rawValue)" } }

  /// Given nothing stored, when People is hidden, then `searchLayout` holds it in Hidden; undo brings it back and the stored
  /// value is again what it was (none); redo hides it again.
  @Test func anEditIsSavedAndUndone() throws {
    let settings = AppSettingsPort(Store())
    let (e, undo) = editor(settings)
    e.hide(.people)
    let saved = try #require(settings.value.searchLayout)
    #expect(SearchLayout.read(saved).hiddenIds { _ in true } == [.people])
    #expect(undo.canUndo)
    undo.undo()
    #expect(settings.value.searchLayout == nil)
    #expect(drawn(e).first == "people:small")
    undo.redo()
    #expect(SearchLayout.read(settings.value.searchLayout).hiddenIds { _ in true } == [.people])
  }

  /// Given each kind of edit, then each is saved once and undone in one step, back to the layout before it.
  @Test func everyEditIsOneUndoStep() {
    let settings = AppSettingsPort(Store())
    let (e, undo) = editor(settings)
    var before: [SearchLayout] = []
    let edits: [(String, () -> Void)] = [
      ("move", { e.move(.places, to: 0) }),
      ("resize", { e.resize(.tags, to: .medium) }),
      ("step", { e.stepSize(.favorites) }),
      ("hide", { e.hide(.camera) }),
      ("restore", { e.restore(.camera) }),
      ("add quick", { _ = e.addQuick(.favorites) }),
      ("move quick", { e.moveQuick(.favorites, to: 0) }),
      ("remove quick", { e.removeQuick(.when) }),
      ("earlier", { _ = e.moveEarlier(.untagged) }),
      ("reset", { e.reset() }),
    ]
    for (name, edit) in edits {
      before.append(e.layout)
      let was = settings.value.searchLayout
      edit()
      #expect(settings.value.searchLayout != was, "\(name) was saved")
      #expect(SearchLayout.read(settings.value.searchLayout).widgets == e.layout.widgets, "\(name) saved what it shows")
    }
    for (name, layout) in zip(edits.map(\.0), before).reversed() {
      undo.undo()
      #expect(e.layout.widgets == layout.widgets && e.layout.hidden == layout.hidden && e.layout.quick == layout.quick, "undo \(name)")
    }
    #expect(!undo.canUndo)
  }

  /// Given a full quick bar, when one more is added, then nothing is saved and nothing is registered to undo: the page says why.
  @Test func aRefusedAddChangesNothing() {
    let settings = AppSettingsPort(Store())
    let (e, undo) = editor(settings)
    #expect(e.addQuick(.favorites) && e.addQuick(.tags))
    let saved = settings.value.searchLayout
    let steps = 2
    #expect(!e.addQuick(.camera))
    #expect(settings.value.searchLayout == saved)
    for _ in 0..<steps { undo.undo() }
    #expect(!undo.canUndo)
  }

  /// Given a move VoiceOver asks for, then it answers where the widget now stands, for the announcement; a move that cannot
  /// change anything answers nil and saves nothing.
  @Test func voiceOverMovesSayWhereTheWidgetIs() {
    let settings = AppSettingsPort(Store())
    let (e, _) = editor(settings)
    #expect(e.moveEarlier(.favorites) == SearchLayout.Position(index: 3, count: 12))
    let saved = settings.value.searchLayout
    #expect(e.moveToStart(.favorites) == SearchLayout.Position(index: 1, count: 12))
    #expect(e.moveEarlier(.favorites) == nil)
    #expect(settings.value.searchLayout != saved)
    let now = settings.value.searchLayout
    #expect(e.moveEarlier(.favorites) == nil)
    #expect(settings.value.searchLayout == now)
    #expect(e.quickEarlier(.when) == SearchLayout.Position(index: 1, count: 3))
  }

  /// Given widgets the page does not draw, then the editor works among the drawn ones, on the page's columns.
  @Test func theEditorWorksOnWhatThePageDraws() {
    let settings = AppSettingsPort(Store())
    let (e, _) = editor(settings)
    e.shown = Set(SearchWidgetID.allCases).subtracting([.people])
    e.columns = 2
    #expect(e.position(of: .when) == SearchLayout.Position(index: 1, count: 11))
    #expect(e.position(of: .people) == nil)
    e.stepSize(.when)
    // When was Small; next by area is Medium, drawn 2×2 on two columns.
    #expect(e.layout.drawn { _ in true }.first { $0.id == .when }?.size == .medium)
  }

  // MARK: End to end

  /// Edit mode, the settings and the next launch: given the page arranged (a move, a resize, a widget hidden and the quick
  /// filters changed), when the app starts again, then the settings it reads give the same page and quick bar; and a stored
  /// value this version cannot read stays stored until the first edit.
  @Test func anArrangedPageSurvivesARestart() {
    let store = Store()
    var settings = AppSettingsPort(store)
    var (e, _) = editor(settings)
    e.move(.text, to: 0)
    e.resize(.people, to: .large)
    e.hide(.albums)
    e.removeQuick(.places)
    _ = e.addQuick(.favorites)
    e.moveQuick(.favorites, to: 0)
    settings = AppSettingsPort(store)
    let read = SearchLayout.read(settings.value.searchLayout)
    #expect(read.drawn { _ in true } == e.layout.drawn { _ in true })
    #expect(read.drawn { _ in true }.first?.id == .text)
    #expect(read.hiddenIds { _ in true } == [.albums])
    #expect(read.quickDrawn { _ in true } == [.favorites, .people, .when])

    let newer = #"{"v":2,"grid":"anything"}"#
    let kept = Store()
    kept.write(String(decoding: (try? JSONEncoder().encode(["searchLayout": newer])) ?? Data(), as: UTF8.self))
    settings = AppSettingsPort(kept)
    (e, _) = editor(settings)
    #expect(e.layout.drawn { _ in true } == SearchWidget.defaultLayout)
    settings.change { $0.theme = .dark }
    #expect(AppSettingsPort(kept).value.searchLayout == newer, "reading and other settings leave it")
    e.hide(.untagged)
    #expect(SearchLayout.read(AppSettingsPort(kept).value.searchLayout).hiddenIds { _ in true } == [.untagged])
  }
}
