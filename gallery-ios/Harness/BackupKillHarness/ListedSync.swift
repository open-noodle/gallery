import CoreAPI
import CoreModel
import Foundation
@testable import CoreDB
@testable import CoreHTTP

/// For the test's fake server, which has no sync stream: what it lists of the user's assets is written as a sync would, as
/// `FakeSync` of the in-process tests does. Against a real server the harness uses the app's `SyncCoordinator`.
final class ListedSync: SyncStatusPort {
  let status = LiveValue(SyncStatus())
  let preferences = LiveValue<UserPreferences?>(nil)
  let release = LiveValue<ServerRelease?>(nil)
  private let db: CoreDatabase
  private let sessions: SessionManager
  private let address: String
  private let now: @Sendable () -> Int64

  init(_ db: CoreDatabase, _ sessions: SessionManager, address: String, now: @escaping @Sendable () -> Int64) {
    self.db = db
    self.sessions = sessions
    self.address = address
    self.now = now
  }

  func edited() -> AsyncStream<RemoteId> { AsyncStream { $0.finish() } }
  func request() {}
  func resync() async -> Bool { await sync() }

  private struct Listed: Decodable {
    let id: String
    let ownerId: String
    let checksum: String
    let name: String
    let visibility: String
    let isTrashed: Bool
    let livePhotoVideoId: String?
    let stackId: String?
  }

  func sync() async -> Bool {
    guard let session = sessions.active?.session, let secret = sessions.secret,
          let url = URL(string: address + "/api/kill-test/assets")
    else { return false }
    var request = URLRequest(url: url)
    request.setValue("immich_access_token=\(secret.token)", forHTTPHeaderField: "Cookie")
    guard let (data, response) = try? await URLSession.shared.data(for: request),
          (response as? HTTPURLResponse)?.statusCode == 200,
          let listed = try? JSONDecoder().decode([Listed].self, from: data)
    else { return false }
    let rows = listed.compactMap { asset -> RemoteAssetRow? in
      guard let id = RemoteId(asset.id), let owner = RemoteId(asset.ownerId), let checksum = Data(base64Encoded: asset.checksum)
      else { return nil }
      var row = RemoteAssetRow(
        id: id, ownerId: owner, checksum: checksum, name: asset.name,
        type: asset.name.lowercased().hasSuffix(".mov") ? "video" : "image", visibility: asset.visibility, createdAt: 1, updatedAt: 1
      )
      row.deletedAt = asset.isTrashed ? 1 : nil
      row.livePhotoVideoId = asset.livePhotoVideoId.flatMap { RemoteId($0) }
      row.stackId = asset.stackId.flatMap { RemoteId($0) }
      return row
    }
    let there = Set(rows.map(\.id)), at = now()
    do {
      try await db.write { transaction in
        try transaction.startSession(session)
        for id in try transaction.query("SELECT id FROM remote_asset", row: { $0.id(0) }) where !there.contains(id) {
          try transaction.delete(.remoteAsset, id)
        }
        try transaction.upsertAssets(rows, viewer: session.account.userId, now: at, zone: .gmt)
        try transaction.completeSync(session, now: at, held: HeldBack(types: [:]))
      }
    } catch {
      return false
    }
    status.update { $0.completedAt = at }
    return true
  }
}
