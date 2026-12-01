import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// What can be done with the photo on screen. Each is registered by the slice that does it; what nobody registered is not shown
/// (15.9).
public enum ViewerItemID: Hashable, Sendable {
  case edit, favorite, addTo
  case action(ViewerAction)
}

/// The photo on screen and where it is shown.
public struct ViewerSubject: Sendable {
  public let key: RowKey
  /// Nil until it was read.
  public let row: ViewerRow?
  /// Of the stack the photo stands for, the one shown.
  public let shown: ViewerRow?
  public let context: ViewerActionContext

  public init(key: RowKey, row: ViewerRow?, shown: ViewerRow? = nil, context: ViewerActionContext) {
    self.key = key
    self.row = row
    self.shown = shown ?? row
    self.context = context
  }
}

public struct ViewerItem {
  public let id: ViewerItemID
  public let title: StringKey
  public let symbol: String
  /// Disabled with "Offline" without a server (4.12).
  public let needsServer: Bool
  public let isDestructive: Bool
  /// Beyond what `ViewerActionContext` says.
  public let shows: @MainActor (ViewerSubject) -> Bool
  /// A heart that is full, with the title it then has.
  public let isOn: @MainActor (ViewerSubject) -> Bool
  public let onTitle: StringKey?
  public let perform: @MainActor (ViewerSubject, any ViewerStage) -> Void
  /// A long press on its button.
  public let held: (@MainActor (ViewerSubject, any ViewerStage) -> Void)?

  public init(
    _ id: ViewerItemID, _ title: StringKey, symbol: String, needsServer: Bool = true, isDestructive: Bool = false,
    shows: @escaping @MainActor (ViewerSubject) -> Bool = { _ in true },
    isOn: @escaping @MainActor (ViewerSubject) -> Bool = { _ in false },
    onTitle: StringKey? = nil, held: (@MainActor (ViewerSubject, any ViewerStage) -> Void)? = nil,
    perform: @escaping @MainActor (ViewerSubject, any ViewerStage) -> Void
  ) {
    self.id = id
    self.title = title
    self.symbol = symbol
    self.needsServer = needsServer
    self.isDestructive = isDestructive
    self.shows = shows
    self.isOn = isOn
    self.onTitle = onTitle
    self.held = held
    self.perform = perform
  }
}

/// What an action may do with the viewer.
@MainActor public protocol ViewerStage: AnyObject {
  func close()
  func showDetails()
  /// A copy of the photo flies into the button the action belongs to.
  func send(to id: ViewerItemID)
  /// Seven hearts, once the server has it.
  func celebrate()
}

/// Which surface the viewer is over, as far as its bars care.
public enum ViewerSurfaceKind: Hashable, Sendable { case normal, trash, locked }

/// What sits where (15.8). Pure.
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

  /// In the order of 15.9, edit first.
  static let inMenu: [ViewerItemID] = [.edit] + ViewerAction.allCases.map { .action($0) }.filter { !underAdd.contains($0) }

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
        if id == .action(.openInfo) { return true }
        return offered(id) && !bar.contains(.item(id)) && !hidden.contains(id)
      } + (kind == .locked ? all : [])
  }
}
