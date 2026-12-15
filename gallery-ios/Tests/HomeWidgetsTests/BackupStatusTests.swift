import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// Backup (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"): the upload extension's own file, and when the widget is
/// drawn again. What each size shows is the shared cases' (`fixtures/widgets/backup.json`).
struct BackupStatusTests {
  /// The extension keeps the newest uploads it saw accepted, 500 at most, and the latest time; a broken file reads as none.
  @Test func theExtensionsFileKeepsTheNewestUploads() async throws {
    try await withFolder { folder in
      #expect(folder.uploadProgress() == nil)
      for at in Int64(1)...Int64(UploadProgress.most + 3) { try folder.noteUploadAccepted(at: at) }
      let progress = try #require(folder.uploadProgress())
      #expect(progress.accepted.count == UploadProgress.most && progress.accepted.first == 4 && progress.lastAcceptedAt == Int64(UploadProgress.most + 3))
      try folder.write(Data("{nope".utf8), ShelfFolder.uploadProgressName)
      #expect(folder.uploadProgress() == nil)
      // Not a picture: a prune keeps it.
      try folder.noteUploadAccepted(at: 9)
      folder.prune(keeping: [])
      #expect(folder.uploadProgress()?.accepted == [9])
    }
  }

  /// A new state is written at once, the rest of the shelf as it was; without a shelf nothing is.
  @Test func aNewStateIsWrittenAlone() async throws {
    try await withFolder { folder in
      let keeper = ShelfKeeper(folder) { 5 }
      let idle = ShelfBackup(total: 10, done: 4, waiting: 6, state: .idle)
      #expect(try await !keeper.setBackup(idle) && folder.shelf() == nil)
      let photo = ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))
      try folder.write(Shelf(writtenAt: 1, account: "a", sets: [.all: ShelfSet([photo])], backup: idle))
      var paused = idle
      paused.state = .paused
      paused.reason = "Waiting for Wi-Fi"
      #expect(try await keeper.setBackup(paused))
      #expect(folder.shelf()?.backup == paused && folder.shelf()?[.all]?.photos == [photo])
      #expect(try await !keeper.setBackup(paused))
    }
  }

  /// Only a new state or reason reloads it: the counts move with every upload, and the view reads those from the file.
  @Test func onlyAStateChangeReloadsIt() {
    let idle = ShelfBackup(total: 10, done: 4, waiting: 6, state: .idle, lastUploadAt: 1)
    let base = Shelf(writtenAt: 1, account: "a", backup: idle)
    var counted = base
    counted.backup?.done = 5
    counted.backup?.lastUploadAt = 2
    #expect(!WidgetKinds.changed(base, counted).contains(WidgetKinds.backup))
    for state in [ShelfBackup.State.running, .paused, .off] {
      var moved = base
      moved.backup?.state = state
      #expect(WidgetKinds.changed(base, moved) == [WidgetKinds.backup])
    }
    var reason = base
    reason.backup?.reason = "Offline"
    #expect(WidgetKinds.changed(base, reason) == [WidgetKinds.backup])
    var gone = base
    gone.backup = nil
    #expect(WidgetKinds.changed(base, gone) == [WidgetKinds.backup])
  }
}
