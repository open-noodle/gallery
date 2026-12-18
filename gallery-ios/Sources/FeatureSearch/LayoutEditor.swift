import CoreModel
import Foundation
import Observation
import UIWidgetGrid

/// Edit mode's changes to the Filters page and the quick filters: the widget grid's editor (`GridEditor`) over
/// `SearchLayout`. Each change leaves the list in packed reading order, is saved at once as `searchLayout`, and is one step of
/// the page's undo manager. It works among what the page draws (`shown`) on the page's columns (two at accessibility text
/// sizes).
public typealias LayoutEditor = GridEditor<SearchLayout>

extension GridEditor where Layout == SearchLayout {
  // MARK: Quick filters

  /// The quick filters drawn here, in order.
  public var quick: [SearchWidgetID] { layout.quickDrawn(isShown) }
  public var isQuickFull: Bool { layout.isQuickFull(isShown) }

  /// False when the bar is full (the page says why with `.reject`) or has it already: nothing is saved.
  public func addQuick(_ id: SearchWidgetID) -> Bool { attempt { [isShown] in $0.addQuick(id, isShown) } }

  public func removeQuick(_ id: SearchWidgetID) { change { $0.removeQuick(id) } }

  public func moveQuick(_ id: SearchWidgetID, to index: Int) { change { [isShown] in $0.moveQuick(id, to: index, isShown) } }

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
}
