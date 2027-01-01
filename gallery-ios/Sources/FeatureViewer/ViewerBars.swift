import CoreModel
import Foundation
import UITimeline

/// What sits where. Pure.
struct ViewerBars: Equatable {
  enum Button: Hashable {
    case item(ViewerItemID)
    case info
    /// Album or space, archive, lock.
    case add
  }

  var bar: [Button] = []
  var add: [ViewerItemID] = []
  var menu: [ViewerItemID] = []

  static let underAdd: [ViewerItemID] = [
    .addTo, .action(.archive), .action(.unarchive), .action(.moveToLockFolder), .action(.removeFromLockFolder)
  ]

  /// In the menu's order, edit first; Spatial Scene, Flutter's button beside the photo, after it. A space's cover and a person's picture beside an album's cover,
  /// putting a photo on top of its stack beside taking the stack apart.
  static let inMenu: [ViewerItemID] = [.edit, .spatialScene] + ViewerAction.allCases.flatMap { action -> [ViewerItemID] in
    switch action {
    case .setAlbumCover: [.action(action), .spaceCover, .personPicture]
    case .unstack: [.putOnTop, .action(action)]
    default: [.action(action)]
    }
  }.filter { !underAdd.contains($0) }

  /// `has`: registered, and shown for this photo by whoever registered it.
  init(_ kind: ViewerSurfaceKind, _ context: ViewerActionContext, readOnly: Bool, has: (ViewerItemID) -> Bool) {
    if readOnly { return }
    func offered(_ id: ViewerItemID) -> Bool {
      guard has(id) else { return false }
      return if case .action(let a) = id { context.shows(a) } else { true }
    }
    let wanted: [Button]
    switch kind {
    case .normal:
      wanted = [.item(.action(.share)), .item(.favorite), .info, .add, .item(.action(.delete))]
    case .trash: wanted = [.item(.action(.restoreTrash)), .info, .item(.action(.delete))]
    case .locked: wanted = [.item(.action(.share))]
    }
    // Trash and locked have no Add; what a locked photo needs of it is in its menu.
    let all = Self.underAdd.filter { offered($0) && kind != .trash && (kind != .locked || $0 != .addTo) }
    add = kind == .normal ? all : []
    let hidden: Set<ViewerItemID> = kind == .trash ? [.edit, .action(.upload)] : kind == .locked ? [.edit] : []
    bar = wanted.filter {
      switch $0 {
      case .info: true
      case .add: !add.isEmpty
      case .item(let id): offered(id)
      }
    }
    menu =
      Self.inMenu.filter { id in
        // Details once: in the menu only when the bar has no button for it.
        if id == .action(.openInfo) { return !bar.contains(.info) }
        return offered(id) && !bar.contains(.item(id)) && !hidden.contains(id)
      } + (kind == .locked ? all : [])
  }
}
