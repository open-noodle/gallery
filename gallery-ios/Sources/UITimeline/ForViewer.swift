#if canImport(UIKit)
import CoreModel
import UIKit

/// What the viewer needs of the grid beyond `rect`, `open`, `reveal` and `hold`.
extension GridView {
  /// Photos on screen, in reading order.
  public var onScreen: [RowKey] {
    guard bounds.width > 0, index.size > 0 else { return [] }
    let g = grid
    let a = max(0, g.at(0, max(0, offset))), b = max(a, g.at(bounds.width - 1, max(0, offset + bounds.height)))
    return (a...b).map { index.key($0) }
  }

  /// The viewer closed on this photo: VoiceOver goes on from its tile.
  public func focusAccessibility(on key: RowKey) {
    guard index.find(key) != nil else { return }
    UIAccessibility.post(notification: .screenChanged, argument: element(key))
  }
}
#endif
