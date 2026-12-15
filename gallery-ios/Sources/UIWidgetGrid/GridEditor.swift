import CoreModel
import Foundation
import Observation

/// Edit mode's changes to a page of widgets (made generic from the Filters page's `LayoutEditor`, #1425): each one leaves
/// the list in packed reading order, is saved at once through `save`, and is one step of the page's undo manager. It works
/// among what the page draws (`shown`) on the page's columns (two at accessibility text sizes). A change of the page's own
/// (the quick bar, pins) goes through `change` or `attempt`, so it is saved and undone the same way.
@MainActor @Observable
public final class GridEditor<Layout: GridHolder> {
  public typealias ID = Layout.ID

  public private(set) var layout: Layout
  /// The page's widgets.
  @ObservationIgnored public var shown: Set<ID>
  @ObservationIgnored public var columns = 4
  /// The page's: shake, or a three-finger swipe.
  @ObservationIgnored public var undo: UndoManager?
  @ObservationIgnored private let save: (Layout) -> Void

  public init(_ layout: Layout, shown: Set<ID>, save: @escaping (Layout) -> Void) {
    self.layout = layout
    self.shown = shown
    self.save = save
  }

  public var isShown: (ID) -> Bool { { [shown] in shown.contains($0) } }

  // MARK: Widgets

  /// A drop: the order the gap showed, sizes included.
  public func arrange(_ order: [GridEntry<ID>]) { change { $0.grid.arrange(order, columns: columns, isShown) } }

  public func move(_ id: ID, to index: Int) { change { $0.grid.move(id, to: index, columns: columns, isShown) } }

  public func resize(_ id: ID, to size: WidgetSize) { change { $0.grid.resize(id, to: size, columns: columns, isShown) } }

  /// A tap on the handle: the next size by area, wrapping to the smallest.
  public func stepSize(_ id: ID) { resize(id, to: layout.grid.nextSize(of: id, isShown)) }

  public func hide(_ id: ID) { change { $0.grid.hide(id, columns: columns, isShown) } }

  /// Back from Hidden at its default size, at the end.
  public func restore(_ id: ID) { change { $0.grid.restore(id, columns: columns, isShown) } }

  /// Onto the page at `index` among the drawn ones.
  public func insert(_ id: ID, size: WidgetSize, at index: Int) {
    change { $0.grid.insert(id, size: size, at: index, columns: columns, isShown) }
  }

  /// Its entry deleted, not into Hidden.
  public func remove(_ id: ID) { change { $0.grid.remove(id, columns: columns, isShown) } }

  /// The page's first-run layout.
  public func reset() { change { $0.reset() } }

  public func position(of id: ID) -> GridPosition? { layout.grid.position(of: id, isShown) }

  // VoiceOver's, Switch Control's and the keyboard's moves: where the widget now stands, nil when nothing could move.

  public func moveEarlier(_ id: ID) -> GridPosition? { moving(id) { $0.grid.moveEarlier(id, columns: columns, isShown) } }
  public func moveLater(_ id: ID) -> GridPosition? { moving(id) { $0.grid.moveLater(id, columns: columns, isShown) } }
  public func moveToStart(_ id: ID) -> GridPosition? { moving(id) { $0.grid.moveToStart(id, columns: columns, isShown) } }
  public func moveToEnd(_ id: ID) -> GridPosition? { moving(id) { $0.grid.moveToEnd(id, columns: columns, isShown) } }

  private func moving(_ id: ID, _ edit: (inout Layout) -> Bool) -> GridPosition? {
    guard attempt(edit) else { return nil }
    return position(of: id)
  }

  /// The page changed its layout itself (a pin unpinned from its row, a pin added while the row is hidden): the editor goes on
  /// from it, saving nothing and registering nothing.
  public func adopt(_ layout: Layout) {
    guard !layout.isSameArrangement(as: self.layout) else { return }
    self.layout = layout
  }

  // MARK: Saving and undoing

  /// Any change of the page's layout, saved and undone as one step.
  public func change(_ edit: (inout Layout) -> Void) {
    var next = layout
    edit(&next)
    commit(next)
  }

  /// A change that may refuse: false, and nothing is saved or registered.
  @discardableResult public func attempt(_ edit: (inout Layout) -> Bool) -> Bool {
    var next = layout
    guard edit(&next) else { return false }
    commit(next)
    return true
  }

  /// Saves `next`, and registers the way back. Nothing that changes nothing.
  private func commit(_ next: Layout) {
    guard !next.isSameArrangement(as: layout) else { return }
    let before = layout
    if let undo, !undo.groupsByEvent { undo.beginUndoGrouping() }
    undo?.registerUndo(withTarget: self) { editor in
      MainActor.assumeIsolated { editor.commit(before) }
    }
    if let undo, !undo.groupsByEvent { undo.endUndoGrouping() }
    layout = next
    save(next)
  }
}

extension GridEditor where Layout.ID: CaseIterable {
  /// Every widget shown, until the page says.
  public convenience init(_ layout: Layout, save: @escaping (Layout) -> Void) {
    self.init(layout, shown: Set(Layout.ID.allCases), save: save)
  }
}
