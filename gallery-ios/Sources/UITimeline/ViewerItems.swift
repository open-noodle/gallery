import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// What can be done with the photo on screen. Each is registered by the slice that does it; what nobody registered is not shown
///.
public enum ViewerItemID: Hashable, Sendable {
  case edit, favorite, addTo
  /// Shows the photo with its depth, or the photo again.
  case spatialScene
  /// The photo becomes the cover of the space whose page the viewer was opened from; Flutter has no such action, the web does.
  case spaceCover
  /// The photo becomes the picture of the person whose page the viewer was opened from, as on the web.
  case personPicture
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
  /// Disabled with "Offline" without a server.
  public let needsServer: Bool
  /// A photo it can be done to without a server all the same.
  public let worksOffline: @MainActor (ViewerSubject) -> Bool
  public let isDestructive: Bool
  /// Beyond what `ViewerActionContext` says.
  public let shows: @MainActor (ViewerSubject) -> Bool
  /// A heart that is full, with the title it then has.
  public let isOn: @MainActor (ViewerSubject) -> Bool
  public let onTitle: StringKey?
  /// Where its name depends on the photo or the server.
  public let titled: (@MainActor (ViewerSubject) -> StringKey)?
  public let perform: @MainActor (ViewerSubject, any ViewerStage) -> Void
  /// A long press on its button.
  public let held: (@MainActor (ViewerSubject, any ViewerStage) -> Void)?

  public init(
    _ id: ViewerItemID, _ title: StringKey, symbol: String, needsServer: Bool = true, isDestructive: Bool = false,
    worksOffline: @escaping @MainActor (ViewerSubject) -> Bool = { _ in false },
    shows: @escaping @MainActor (ViewerSubject) -> Bool = { _ in true },
    isOn: @escaping @MainActor (ViewerSubject) -> Bool = { _ in false },
    onTitle: StringKey? = nil, titled: (@MainActor (ViewerSubject) -> StringKey)? = nil,
    held: (@MainActor (ViewerSubject, any ViewerStage) -> Void)? = nil,
    perform: @escaping @MainActor (ViewerSubject, any ViewerStage) -> Void
  ) {
    self.id = id
    self.title = title
    self.symbol = symbol
    self.needsServer = needsServer
    self.worksOffline = worksOffline
    self.isDestructive = isDestructive
    self.shows = shows
    self.isOn = isOn
    self.onTitle = onTitle
    self.titled = titled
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
  /// What an item says about the photo has changed.
  func refresh()
}

/// Which surface the viewer is over, as far as its bars care.
public enum ViewerSurfaceKind: Hashable, Sendable { case normal, trash, locked }
