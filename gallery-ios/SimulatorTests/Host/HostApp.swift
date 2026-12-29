@testable import CoreDB
import CoreDevice
import CoreModel
import Foundation
import GalleryPhotos
import Photos
import SwiftUI

/// Something for the tests to run in: photos are only given to an app. With `-prompts` it also does what the system asks the
/// person about, for PromptTests to answer; with `-screen` it shows one of the slice's screens.
@main
struct HostApp: App {
  @State private var result = "waiting"

  var body: some Scene {
    WindowGroup {
      if let screen = UserDefaults.standard.string(forKey: "screen") { Screens(screen: screen) } else { prompts }
    }
  }

  private var prompts: some View {
    Text(verbatim: result)
      .accessibilityIdentifier("result")
      .task {
        guard ProcessInfo.processInfo.arguments.contains("-prompts") else { return }
        result = "running"
        do {
          result = try await Prompts().run() ?? "passed"
        } catch {
          result = "\(error)"
        }
      }
  }
}

/// Hiding, deleting and reverting as a person does it, and what the index makes of it.
private struct Prompts {
  let library = SystemPhotoLibrary()

  /// What is wrong, or nil.
  func run() async throws -> String? {
    let folder = try Media.folder()
    let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path)
    let store = DeviceStore(db), scanner = DeviceScanner(library, store)
    func ids() async throws -> Set<String> {
      Set(try await db.read { try $0.query("SELECT id FROM device_asset WHERE available = 1") { $0.text(0) } })
    }
    let hidden = try await Person.photo("hidden.JPG"), deleted = try await Person.photo("deleted.JPG"), stays = try await Person.photo("stays.JPG")
    let album = try await Person.album("S7 prompts", [hidden, deleted, stays])
    guard try await scanner.scan().isComplete, try await ids().isSuperset(of: [hidden, deleted, stays]) else { return "first scan" }

    try await Person.hide(hidden)
    let afterHide = try await scanner.scan()
    guard afterHide.isComplete, try await !ids().contains(hidden), try await ids().contains(stays) else { return "hidden" }
    guard try await library.photos([DeviceKey(hidden)]).isEmpty else { return "a hidden photo is read" }
    guard try await !library.list().contains(where: { $0.key.localIdentifier == hidden }) else { return "a hidden photo is listed" }
    guard try await !library.members(of: album).contains(DeviceKey(hidden)) else { return "a hidden photo is in its album" }

    try await Person.delete(deleted)
    guard try await scanner.scan().isComplete, try await !ids().contains(deleted) else { return "deleted" }

    // What `CheckedDeletion` guards against: with the photo Photos shows for a burst go the frames it does not show.
    let burst = try await Person.burst(4)
    guard try await scanner.scan().isComplete, try await ids().isSuperset(of: burst) else { return "a burst" }
    try await Person.delete(burst[3])
    guard try await scanner.scan().isComplete, try await ids().intersection(burst) == Set(burst.prefix(3)) else { return "a frame alone" }
    try await Person.delete(burst[0])
    guard try await scanner.scan().isComplete, try await ids().isDisjoint(with: burst) else { return "the cover took no frame along" }

    // Nothing but the Photos app can show it again: a hidden photo is not given out, not even when hidden ones are asked for.
    let inside = try await db.read {
      try $0.query("""
        SELECT d.id FROM device_album a JOIN device_album_asset m ON m.album_key = a.album_key
        JOIN device_asset d ON d.row_key = m.row_key WHERE a.id = ?1
        """, album) { $0.text(0) }
    }
    guard inside == [stays] else { return "album: \(inside)" }
    try await Person.deleteAlbum(album)
    guard try await scanner.scan().isComplete, try await ids().contains(stays) else { return "deleted album" }
    let left = try await db.read { try $0.single("SELECT count(*) FROM device_album WHERE id = ?1", album) { $0.int(0) } }
    guard left == 0 else { return "the album is still there" }
    let full = try await scanner.scan(full: true)
    guard full.isComplete, full.read.isEmpty else { return "the history led elsewhere: \(full)" }
    await db.close()
    return nil
  }
}
