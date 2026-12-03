import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import FeatureFolders
import FeatureShell
import Foundation
import UITimeline

// The folder view's joints (36): its calls, and the viewer over a folder's photos.

extension FolderPorts {
  static func live(_ caller: ApiCaller, _ connection: ServerConnection, _ session: Session, timelines: DatabaseTimelines) -> FolderPorts {
    let calls = FolderCalls(caller), link = connection.link
    return FolderPorts(
      paths: { try await calls.paths() }, photos: { try await calls.photos(in: $0) },
      picture: { id, side in await Features.picture(connection, session, ["assets", id.description, "thumbnail"], side: side) },
      isOnline: { link.value?.isAvailable == true },
      online: {
        AsyncStream { put in
          let task = Task {
            for await now in link.values() { put.yield(now?.isAvailable == true) }
            put.finish()
          }
          put.onTermination = { _ in task.cancel() }
        }
      },
      // A sync wrote photos: Flutter reads the folders again on its `remoteContentChangedCount`.
      changes: { timelines.factChanges() }
    )
  }
}

/// The photos of a folder as the viewer pages through them: those this device has a row for, in the folder's order. A locked
/// or trashed one is not among them (`photoFacts` has no locked rows at all).
struct FolderViewerList {
  let db: CoreDatabase

  func index(_ ids: [RemoteId]) async -> (TimelineIndex, [RemoteId: RowKey]) {
    let rows = (try? await DatabaseWidgetPhotos(db).rows(ids)) ?? []
    var found: [RemoteId: PhotoFacts] = [:]
    for row in rows where row.visibility != "locked" && !row.isTrashed && !row.facts.isLocked {
      if let id = row.facts.ref.remote { found[id] = row.facts }
    }
    let shown = ids.compactMap { found[$0] }
    let snapshot = IndexSnapshot(
      version: 1, keysHigh: shown.map { $0.ref.row.high }, keysLow: shown.map { $0.ref.row.low },
      days: shown.map { Int32(clamping: Int64(floor(Double($0.createdAt) / 86_400_000))) }, colors: shown.map { _ in 0 },
      flags: shown.map { ($0.kind == .video ? TileFlags.video.union(.onServer) : .onServer).rawValue }
    )
    var keys: [RemoteId: RowKey] = [:]
    for facts in shown { if let id = facts.ref.remote { keys[id] = facts.ref.row } }
    return (TimelineIndex(snapshot), keys)
  }
}

extension ShellModel {
  /// Back to a folder of the stack, from a breadcrumb; one that is not on it (a link straight into a folder) is pushed.
  @MainActor func goToFolder(_ path: String) {
    var stack = paths[place] ?? []
    if let at = stack.lastIndex(of: .folder(path)) {
      stack.removeSubrange((at + 1)...)
      paths[place] = stack
    } else {
      open(.folder(path))
    }
  }
}
