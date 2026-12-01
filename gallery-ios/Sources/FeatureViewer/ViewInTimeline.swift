import CoreAPI
import CoreModel
import Foundation

/// A photo a timeline is asked to stand at. It waits until that timeline can, and is answered once
/// (`scroll_to_asset_notifier.provider.dart`).
@MainActor public final class ScrollTarget {
  public struct Request: Hashable, Sendable {
    public let key: RowKey
    /// Nil for the main timeline. A space's timeline stands over the main one, which is there too and must leave this alone.
    public let space: RemoteId?
    /// The same photo asked for twice is two requests.
    let number: Int
  }

  public private(set) var request: Request?
  /// Called at every request, also for the same photo again.
  public var onRequest: () -> Void = {}
  private var count = 0

  public init() {}

  public func ask(_ key: RowKey, in space: RemoteId? = nil) {
    count += 1
    request = Request(key: key, space: space, number: count)
    onRequest()
  }

  /// The request for this timeline, which is then answered.
  public func take(for space: RemoteId?) -> RowKey? {
    guard let r = request, r.space == space else { return nil }
    request = nil
    return r.key
  }
}

/// What "View in timeline" needs of the app, in the order it needs it (`view_in_timeline_action.dart`).
@MainActor public protocol TimelineJump: AnyObject {
  func closeViewer() async
  /// Its results stand where the timeline will.
  func leaveSearch()
  /// Personal or Spaces alone may hide the photo.
  func showBothLibraries()
  func openMainTimeline() async
  /// Returns when it closes again.
  func openSpace(_ id: RemoteId) async
}

@MainActor public struct ViewInTimeline {
  private let library: any ViewerLibrary
  private let user: RemoteId?
  private let target: ScrollTarget
  private let jump: any TimelineJump

  public init(_ library: any ViewerLibrary, user: RemoteId?, target: ScrollTarget, jump: any TimelineJump) {
    self.library = library
    self.user = user
    self.target = target
    self.jump = jump
  }

  /// The space whose timeline holds the photo, if the viewer only has it through one. A photo of the viewer's own is in their
  /// timeline whatever else it is in.
  func space(_ row: ViewerRow) async -> RemoteId? {
    guard let user, let asset = row.ref.remote, row.owner != user else { return nil }
    // The jump happens either way.
    return (try? await library.space(with: asset, for: user)) ?? nil
  }

  public func show(_ row: ViewerRow) async {
    let space = await space(row)
    await jump.closeViewer()
    jump.leaveSearch()
    if let space {
      // Asked for first: opening it lasts until it closes.
      target.ask(row.ref.row, in: space)
      await jump.openSpace(space)
    } else {
      jump.showBothLibraries()
      await jump.openMainTimeline()
      target.ask(row.ref.row)
    }
  }
}
