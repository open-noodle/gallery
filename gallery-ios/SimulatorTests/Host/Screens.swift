@testable import CoreAPI
import CoreModel
import FeatureBackup
import Foundation
import SwiftUI

/// The screens of slice 7 with made-up albums, to look at: `-screen albums|access -access limited`.
struct Screens: View {
  let screen: String
  @State private var catalog = ShownCatalog(access: UserDefaults.standard.string(forKey: "access").flatMap { PhotoAccess(rawValue: $0) } ?? .full)
  @State private var opened: String?

  var body: some View {
    if screen == "backup" {
      BackupScreens(state: UserDefaults.standard.string(forKey: "state") ?? "done")
    } else {
      albums
    }
  }

  private var albums: some View {
    NavigationStack {
      if screen == "access" {
        PhotoAccessScreen(catalog)
      } else {
        AlbumSelectionScreen(catalog, AlbumSelectionModel(catalog, ShownCatalog.account)) { opened = $0.name }
          .navigationDestination(item: $opened) { Text($0).navigationTitle($0) }
      }
    }
  }
}

final class ShownCatalog: DeviceCatalog {
  static let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")
  let index: LiveValue<IndexStatus>
  let hashing = LiveValue(HashStatus(phase: .upToDate))
  private let stored: LiveValue<[DeviceAlbum]>

  init(access: PhotoAccess) {
    index = LiveValue(IndexStatus(access: access, phase: .upToDate))
    let albums: [(String, DeviceAlbumKind, Int, AlbumSelection)] = [
      ("Recents", .library, 48_213, .selected), ("Live Photos", .smart, 12_040, .none), ("Videos", .smart, 3_211, .none),
      ("Holidays in the mountains with everybody", .user, 812, .selected), ("Screenshots", .smart, 640, .excluded),
      ("Family", .shared, 412, .selected), ("Favorites", .smart, 377, .none), ("WhatsApp", .user, 96, .excluded), ("Portrait", .smart, 12, .none),
      ("Panoramas", .smart, 3, .none), ("Selfies", .smart, 0, .none),
    ]
    stored = LiveValue(UserDefaults.standard.bool(forKey: "empty") ? [] : albums.map {
      DeviceAlbum(id: $0.0, name: $0.0, kind: $0.1, count: $0.2, selection: $0.3)
    })
  }

  func requestAccess() async -> PhotoAccess {
    index.update { $0.access = .full }
    return .full
  }

  func pickMore() async {}

  func albums(_: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> {
    let values = stored.values()
    return AsyncThrowingStream { continuation in
      Task { for await albums in values { continuation.yield(albums) } }
    }
  }

  func choose(_: AccountKey, _ choices: [String: AlbumSelection]) async throws {
    stored.update { albums in
      for i in albums.indices { if let selection = choices[albums[i].id] { albums[i].selection = selection } }
    }
  }

  func refresh() async {}
  func retryFailed() async throws {}
  func currentVersion(_: DeviceKey) async throws -> DeviceVersion? { nil }
  func storeChecksum(_: DeviceKey, _: DeviceVersion, sha1 _: Data, paired _: Data?) async throws -> Bool { false }
  func rememberUploaded(_: DeviceKey, sha1 _: Data) async throws {}
}
