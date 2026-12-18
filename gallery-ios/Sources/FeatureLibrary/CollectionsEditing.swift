import CoreGraphics
import CoreModel
import Foundation
import Observation
import UIWidgetGrid

// Edit mode of the Collections page (#1425): the widget grid's editor (`GridEditor`, the Filters page's) over
// `CollectionsLayout`, and the page's own changes, which move pins between the Pinned row and the page. Every change is saved
// at once and is one step of the page's undo, the pins' order included.

/// The Collections page's editor: the grid's, over its layout.
public typealias CollectionsEditor = GridEditor<CollectionsLayout>

extension GridEditor where Layout == CollectionsLayout {
  /// A drop: `order` as the gap showed it. A pin carried out of the Pinned row has no entry yet: it is placed where its gap
  /// stood, at the size it was carried at, and the rest as ordered, in one change.
  public func arrange(_ order: [GridEntry<ID>], _ c: CollectionsContext) {
    change { layout in
      for (index, entry) in order.enumerated() {
        guard case let .pin(text) = entry.id, !layout.grid.widgets.contains(where: { $0.id == entry.id.rawValue }) else { continue }
        layout.place(text, at: index, size: entry.size, columns: columns, c)
      }
      layout.grid.arrange(order, columns: columns, isShown)
    }
  }

  /// A pin of the row onto the page, a tile at `index` among those drawn.
  public func place(_ pin: String, at index: Int, _ c: CollectionsContext) {
    change { $0.place(pin, at: index, columns: columns, c) }
  }

  /// A pin widget back into the row at `index` of `CollectionsLayout.rowPins`: the pins' new order.
  public func putBack(_ pin: String, at index: Int, _ c: CollectionsContext) -> [String] {
    var pins = c.pins
    change { pins = $0.putBack(pin, at: index, columns: columns, c) }
    return pins
  }

  /// Unpinning: its widget, if it has one, off the page. The pins without it.
  public func unpin(_ pin: String, _ c: CollectionsContext) -> [String] {
    var pins = c.pins
    change { pins = $0.unpin(pin, columns: columns, c) }
    return pins
  }
}

/// The Collections page while it is arranged, and the moves of its pins, wherever they are asked for (edit mode, the row's
/// menu, VoiceOver). The layout's changes go through `editor`, the pins' through `LibraryModel`; a change of both is one step
/// of the undo manager.
@MainActor @Observable public final class CollectionsEditing {
  @ObservationIgnored public let model: LibraryModel
  public let editor: CollectionsEditor
  public private(set) var isEditing = false
  /// The pin sheet, from the header's "+ Add".
  public var isAdding = false
  /// Reset's question.
  public var asksReset = false
  /// The Pinned row in the window while it is drawn (zero otherwise), and each of its pins' cards, by pin: where a pin
  /// dropped on it goes.
  @ObservationIgnored public var rowFrame: CGRect = .zero
  @ObservationIgnored public var rowCards: [String: CGRect] = [:]
  #if canImport(UIKit)
  /// What a finger is doing to the widgets.
  @ObservationIgnored public let gestures = EditGestures<CollectionsWidgetID>(metrics: .collections)
  #endif

  public init(_ model: LibraryModel) {
    self.model = model
    editor = CollectionsEditor(model.layout, shown: []) { [weak model] in model?.setLayout($0) }
  }

  /// Read-only mode arranges nothing, as it changes no pin (today's rule).
  public var canEdit: Bool { !model.services.isReadOnly() }

  public func enter() {
    guard canEdit else { return }
    isEditing = true
  }

  public func leave() {
    isEditing = false
    isAdding = false
  }

  /// What the page draws now, before it is drawn: the editor goes on from the model's layout (which the page may have changed
  /// itself), among the widgets shown here. Read-only mode ends edit mode.
  public func sync() {
    editor.adopt(model.layout)
    editor.shown = model.shownWidgets
    if isEditing, !canEdit { leave() }
  }

  private var context: CollectionsContext { model.layoutContext }

  // MARK: The grid

  /// A widget dropped where the gap stood; a pin carried out of the row, placed there.
  public func drop(_ order: [GridEntry<CollectionsWidgetID>]) { editor.arrange(order, context) }

  /// A widget let go of: a pin over the Pinned row goes into it, before the pin there right of the finger; anything else
  /// stays the grid's (false).
  public func dropOnRow(_ id: CollectionsWidgetID, at finger: CGPoint) -> Bool {
    guard case let .pin(text) = id, isOverRow(finger) else { return false }
    let index = rowIndex(at: finger.x, without: text)
    if editor.layout.grid.widgets.contains(where: { $0.id == id.rawValue }) {
      putBack(text, at: index)
    } else {
      moveInRow(text, to: index)
    }
    return true
  }

  /// Over the Pinned row, give or take a little above and below it.
  public func isOverRow(_ point: CGPoint) -> Bool { rowFrame != .zero && rowFrame.insetBy(dx: 0, dy: -8).contains(point) }

  /// Where in the row a pin at `x` would stand: after each of the others whose middle is left of it.
  /// Before the first pin drawn right of `x`; after the last when none is. A pin not drawn (its page not known yet) keeps its
  /// place among the others.
  public func rowIndex(at x: CGFloat, without pin: String) -> Int {
    let others = model.rowTexts.filter { $0 != pin }
    return others.firstIndex { (rowCards[$0]?.midX ?? -.infinity) > x } ?? others.count
  }

  // MARK: Pins

  /// "Place on page": a tile just after the Pinned row, or first where the row is not drawn.
  public func place(_ pin: String) {
    let drawn = editor.layout.drawn(context)
    let at = drawn.firstIndex { $0.id == .section(.pinned) }.map { $0 + 1 } ?? 0
    editor.place(pin, at: at, context)
  }

  /// A pin widget back in the row, before the pin the row draws at `index` (last past them), the pins reordered to match.
  public func putBack(_ pin: String, at index: Int) {
    guard canPutBack else { return }
    let c = context
    together {
      setPins(editor.putBack(pin, at: rowIndex(index, without: pin, c), c))
    }
  }

  /// "+ Add" in edit mode: at the end of the row, or with the row hidden a tile at the start of the page
  /// (`CollectionsLayout.pinned`), as pinning from anywhere; here one step of the page's undo.
  public func add(_ route: Route) {
    let pins = Pins.add(model.pins, route)
    guard pins != model.pins else { return }
    let text = model.text(route)
    together {
      setPins(model.pinTexts + [text])
      editor.change { $0.pinned(text, model.layoutContext) }
    }
  }

  /// Whether a pin widget may go back into the Pinned row: not while the row is hidden, where it would be out of sight.
  public var canPutBack: Bool { !editor.layout.hidesRow }

  /// "Put back in Pinned row": at the row's end.
  public func putBack(_ pin: String) { putBack(pin, at: .max) }

  /// A pin of the row dragged along it, to stand before the pin the row draws at `index` (last past them).
  public func moveInRow(_ pin: String, to index: Int) {
    let c = context
    var layout = editor.layout
    let pins = layout.putBack(pin, at: rowIndex(index, without: pin, c), c)
    guard pins != c.pins else { return }
    together { setPins(pins) }
  }

  /// VoiceOver's move in the row: one place earlier (-1) or later (1) among the pins it draws.
  public func rowStep(_ pin: String, by step: Int) {
    let row = model.rowTexts
    guard let at = row.firstIndex(of: pin), row.indices.contains(at + step) else { return }
    // Among the others: earlier, before the one before it; later, before the one two on (last past them).
    moveInRow(pin, to: at + step)
  }

  /// Off the row or the page, and out of `libraryPins`.
  public func unpin(_ pin: String) {
    let c = context
    together { setPins(editor.unpin(pin, c)) }
  }

  /// `index` among the pins the row draws, without `pin`, as an index of the layout's row pins (which also holds pins whose
  /// page is not here).
  private func rowIndex(_ index: Int, without pin: String, _ c: CollectionsContext) -> Int {
    let drawn = model.rowTexts.filter { $0 != pin }
    guard index >= 0, index < drawn.count else { return .max }
    return editor.layout.rowPins(c).filter { $0 != pin }.firstIndex(of: drawn[index]) ?? .max
  }

  /// `libraryPins` as `texts`, undone with the layout's change of the same step.
  private func setPins(_ texts: [String]) {
    let before = model.pinTexts
    guard texts != before else { return }
    model.setPins(texts)
    editor.undo?.registerUndo(withTarget: self) { editing in
      MainActor.assumeIsolated { editing.together { editing.setPins(before) } }
    }
  }

  /// One undo step, even where the undo manager does not group by event.
  private func together(_ body: () -> Void) {
    let grouping = editor.undo.map { !$0.groupsByEvent } ?? false
    if grouping { editor.undo?.beginUndoGrouping() }
    body()
    if grouping { editor.undo?.endUndoGrouping() }
  }
}

#if canImport(UIKit)
extension GridMetrics {
  /// The Collections page's grid: 57-point cells and 9-point gaps, the Filters page's at the standard text size, not scaled
  /// with the text (its shelves size their own type, and its bands measure themselves); the approved feel.
  public static let collections = GridMetrics(cell: 57, gap: 9, feel: .approved)
}
#endif
