import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import UITimeline

/// The viewer's Edit, for its registry: first in the menu, hidden in trash and the locked folder by the bars, disabled
/// with "Offline" without a server, unless the photo is edited on this device. `open` shows the editor for the photo.
@MainActor public enum EditorItems {
  public static func edit(_ entry: EditorEntry, open: @escaping @MainActor (ViewerRow) -> Void) -> ViewerItem {
    ViewerItem(
      .edit, S.edit, symbol: "slider.horizontal.3", worksOffline: { s in (s.shown ?? s.row).map { entry.onDevice($0) != nil } ?? false },
      shows: { s in (s.shown ?? s.row).map(entry.offers) ?? false }
    ) { s, _ in
      if let row = s.shown ?? s.row, entry.offers(row) { open(row) }
    }
  }
}

/// A selection's quick rotation (web's `RotateAction`, Gallery's batch rotate), for the selection's More menu.
public struct RotationChoice: Hashable, Sendable, Identifiable {
  public let quarterTurns: Int
  public let title: StringKey
  public let symbol: String
  public var id: Int { quarterTurns }

  /// In the order they are read: left, right, then 180°.
  public static let all = [
    RotationChoice(quarterTurns: 3, title: S.rotate_left, symbol: "rotate.left"),
    RotationChoice(quarterTurns: 1, title: S.rotate_right, symbol: "rotate.right"),
    RotationChoice(quarterTurns: 2, title: S.rotate_180, symbol: "arrow.trianglehead.2.clockwise.rotate.90"),
  ]
}
