import CoreModel
import Foundation
import Observation

/// Edit mode's changes to the Filters page and the quick filters (search spec 6.6 "Edit mode"): each one leaves the list in
/// packed reading order, is saved at once as `searchLayout`, and is one step of the page's undo manager. It works among what
/// the page draws (`shown`) on the page's columns (two at accessibility text sizes, 6.14).
@MainActor @Observable
public final class LayoutEditor {
  public private(set) var layout: SearchLayout
  /// The page's widgets; all of them until the page says.
  @ObservationIgnored public var shown = Set(SearchWidgetID.allCases)
  @ObservationIgnored public var columns = 4
  /// The page's: shake, or a three-finger swipe.
  @ObservationIgnored public var undo: UndoManager?
  @ObservationIgnored private let save: (SearchLayout) -> Void

  public init(_ layout: SearchLayout, save: @escaping (SearchLayout) -> Void) {
    self.layout = layout
    self.save = save
  }

  private var isShown: (SearchWidgetID) -> Bool { { [shown] in shown.contains($0) } }

  // MARK: Widgets

  /// A drop: the order the gap showed, sizes included.
  public func arrange(_ order: [WidgetEntry]) { change { $0.arrange(order, columns: columns, isShown) } }

  public func move(_ id: SearchWidgetID, to index: Int) { change { $0.move(id, to: index, columns: columns, isShown) } }

  public func resize(_ id: SearchWidgetID, to size: WidgetSize) { change { $0.resize(id, to: size, columns: columns, isShown) } }

  /// A tap on the handle: the next size by area, wrapping to the smallest.
  public func stepSize(_ id: SearchWidgetID) { resize(id, to: layout.nextSize(of: id, isShown)) }

  public func hide(_ id: SearchWidgetID) { change { $0.hide(id, columns: columns, isShown) } }

  /// Back from Hidden at its default size, at the end.
  public func restore(_ id: SearchWidgetID) { change { $0.restore(id, columns: columns, isShown) } }

  /// The default widgets, sizes and quick filters.
  public func reset() { change { $0.reset() } }

  public func position(of id: SearchWidgetID) -> SearchLayout.Position? { layout.position(of: id, isShown) }

  // VoiceOver's, Switch Control's and the keyboard's moves (6.14): where the widget now stands, nil when nothing could move.

  public func moveEarlier(_ id: SearchWidgetID) -> SearchLayout.Position? { moving(id) { $0.moveEarlier(id, columns: columns, isShown) } }
  public func moveLater(_ id: SearchWidgetID) -> SearchLayout.Position? { moving(id) { $0.moveLater(id, columns: columns, isShown) } }
  public func moveToStart(_ id: SearchWidgetID) -> SearchLayout.Position? { moving(id) { $0.moveToStart(id, columns: columns, isShown) } }
  public func moveToEnd(_ id: SearchWidgetID) -> SearchLayout.Position? { moving(id) { $0.moveToEnd(id, columns: columns, isShown) } }

  private func moving(_ id: SearchWidgetID, _ edit: (inout SearchLayout) -> Bool) -> SearchLayout.Position? {
    var next = layout
    guard edit(&next) else { return nil }
    commit(next)
    return position(of: id)
  }

  // MARK: Quick filters

  /// The quick filters drawn here, in order.
  public var quick: [SearchWidgetID] { layout.quickDrawn(isShown) }
  public var isQuickFull: Bool { layout.isQuickFull(isShown) }

  /// False when the bar is full (the page says why with `.reject`) or has it already: nothing is saved.
  public func addQuick(_ id: SearchWidgetID) -> Bool {
    var next = layout
    guard next.addQuick(id, isShown) else { return false }
    commit(next)
    return true
  }

  public func removeQuick(_ id: SearchWidgetID) { change { $0.removeQuick(id) } }

  public func moveQuick(_ id: SearchWidgetID, to index: Int) { change { $0.moveQuick(id, to: index, isShown) } }

  public func quickPosition(of id: SearchWidgetID) -> SearchLayout.Position? {
    let quick = self.quick
    return quick.firstIndex(of: id).map { SearchLayout.Position(index: $0 + 1, count: quick.count) }
  }

  public func quickEarlier(_ id: SearchWidgetID) -> SearchLayout.Position? { quickMove(id) { $0 - 1 } }
  public func quickLater(_ id: SearchWidgetID) -> SearchLayout.Position? { quickMove(id) { $0 + 1 } }
  public func quickToStart(_ id: SearchWidgetID) -> SearchLayout.Position? { quickMove(id) { _ in 0 } }
  public func quickToEnd(_ id: SearchWidgetID) -> SearchLayout.Position? { quickMove(id) { [quick] _ in quick.count - 1 } }

  private func quickMove(_ id: SearchWidgetID, _ to: (Int) -> Int) -> SearchLayout.Position? {
    let quick = self.quick
    guard let at = quick.firstIndex(of: id) else { return nil }
    let index = to(at)
    guard index != at, quick.indices.contains(index) else { return nil }
    moveQuick(id, to: index)
    return quickPosition(of: id)
  }

  // MARK: Saving and undoing

  private func change(_ edit: (inout SearchLayout) -> Void) {
    var next = layout
    edit(&next)
    commit(next)
  }

  /// Saves `next`, and registers the way back. Nothing that changes nothing.
  private func commit(_ next: SearchLayout) {
    guard next.widgets != layout.widgets || next.hidden != layout.hidden || next.quick != layout.quick else { return }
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
