import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureBackup

/// The card and page of photos deleted on the server: what is deleted is what the user chose of what is offered now, and the
/// toast says what went and what stayed.
struct DeletedOnServerPageTests {
  final class Removal: DeletedOnServerRemoval {
    let state = Mutex<(asked: [[DeviceKey]], answer: @Sendable (Set<DeviceKey>) -> CopyDeletion)>(([], { CopyDeletion(deleted: $0) }))
    var asked: [[DeviceKey]] { state.withLock { $0.asked } }
    func remove(_ photos: [DeletedOnServer]) async -> CopyDeletion {
      state.withLock { state in
        state.asked.append(photos.map(\.device))
        return state.answer(Set(photos.map(\.device)))
      }
    }
  }

  private func photo(_ name: String, sha1: UInt8 = 1) -> DeletedOnServer {
    DeletedOnServer(
      device: DeviceKey(name), row: RowKey(low: 1), name: name, createdAt: 0, sha1: Data(repeating: sha1, count: 20),
      version: DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: ""), isInherited: false,
      isInTrash: true
    )
  }

  @Test func onlyTheChosenOfWhatIsOfferedNowAreHandedOn() async {
    let removal = Removal(), offered = ["a", "b", "c"].map { photo($0) }
    var outcome = await BackupModel.delete([DeviceKey("a"), DeviceKey("c"), DeviceKey("gone")], of: offered, with: removal)
    #expect(removal.asked == [[DeviceKey("a"), DeviceKey("c")]])
    #expect(outcome == DeviceDeletionOutcome(deleted: 2))
    outcome = await BackupModel.delete(nil, of: offered, with: removal)
    #expect(removal.asked.last == offered.map(\.device))
    // Nothing offered any more: nobody is asked.
    outcome = await BackupModel.delete([DeviceKey("x")], of: [], with: removal)
    #expect(removal.asked.count == 2 && outcome == DeviceDeletionOutcome(kept: 1))
    outcome = await BackupModel.delete(nil, of: nil, with: removal)
    #expect(removal.asked.count == 2 && outcome.failed)
  }

  /// Cleanup's trash takes from this device only the copies of what it trashed: other photos deleted on the server stay offered
  /// on the backup screen, for the user to decide.
  @Test func cleanupTakesOnlyTheCopiesOfWhatItTrashed() {
    let offered = [photo("a", sha1: 1), photo("b", sha1: 2), photo("c", sha1: 1), photo("d", sha1: 3)]
    #expect(BackupModel.copies(of: [Data(repeating: 1, count: 20)], in: offered) == [DeviceKey("a"), DeviceKey("c")])
    #expect(BackupModel.copies(of: [Data(repeating: 9, count: 20)], in: offered).isEmpty)
    #expect(BackupModel.copies(of: [], in: offered).isEmpty)
  }

  @Test func whatStayedIsSaid() async {
    let removal = Removal(), offered = ["a", "b", "c"].map { photo($0) }
    removal.state.withLock { $0.answer = { _ in CopyDeletion(deleted: [DeviceKey("a")], kept: [DeviceKey("b"): .differs, DeviceKey("c"): .gone]) } }
    #expect(await BackupModel.delete(nil, of: offered, with: removal) == DeviceDeletionOutcome(deleted: 1, kept: 2))
    removal.state.withLock { $0.answer = { _ in CopyDeletion(declined: true) } }
    #expect(await BackupModel.delete(nil, of: offered, with: removal) == DeviceDeletionOutcome(kept: 3, declined: true))
    // Where the app has no way to delete, nothing goes.
    let none = await BackupModel.delete(nil, of: offered, with: NoDeletedOnServerRemoval())
    #expect(none.deleted == 0 && none.kept == 3)
  }

  @Test func theToastSaysHowItEnded() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.removed(DeviceDeletionOutcome(deleted: 3)) == "Moved 3 assets to device trash")
    #expect(tr.removed(DeviceDeletionOutcome(deleted: 2, kept: 1)) == "Moved 2 assets to device trash, 1 copy on this device was kept")
    #expect(tr.removed(DeviceDeletionOutcome(kept: 2)) == "2 copies on this device were kept")
    #expect(tr.removed(DeviceDeletionOutcome(kept: 2, declined: true)) == "The copies on this device stay.")
    #expect(tr.removed(DeviceDeletionOutcome(failed: true)) == tr(S.errors_something_went_wrong))
    #expect(tr.chosen(.keptOff(2)) == "2 photos are no longer uploaded")
  }

  @Test func theCardSaysHowManyAndWhatDeletingMeans() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.count(S.backup_deleted_on_server_title, 1) == "1 photo deleted on your server is still on this device")
    #expect(tr.count(S.backup_deleted_on_server_title, 4) == "4 photos deleted on your server are still on this device")
    let text = tr(S.backup_deleted_on_server_text)
    #expect(text.contains("iCloud") && text.contains("Recently Deleted") && text.contains("30 days"))
    #expect(tr(S.control_bottom_app_bar_delete_from_local) == "Delete from device")
  }

  @Test(arguments: SayTests.locales.dropFirst())
  func theWordsAreTranslated(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag)), en = StringCatalog.shared.strings(.english)
    for key in [
      S.backup_deleted_on_server_text, S.backup_keep_on_device, S.backup_deleted_for_good, S.backup_review,
      S.backup_deleted_on_server_short,
    ] {
      #expect(tr(key) != en(key) && !tr(key).isEmpty, "\(tag) \(key)")
    }
    let title = tr.count(S.backup_deleted_on_server_title, 3)
    #expect(title != en.count(S.backup_deleted_on_server_title, 3) && title.contains("3"), "\(tag)")
  }
}
