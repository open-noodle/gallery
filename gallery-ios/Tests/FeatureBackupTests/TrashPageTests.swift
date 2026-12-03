import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureBackup

/// The trash group says which copy is in the server's trash and restores it; nothing is left for the user to decide elsewhere.
struct TrashPageTests {
  private func photo(_ name: String, _ standing: PhotoStanding, _ trashed: TrashedAsset?) -> StandingPhoto {
    StandingPhoto(
      device: DeviceKey(name), row: RowKey(low: 1), name: name, createdAt: 0, sha1: nil, standing: standing, reason: nil,
      trashed: trashed)
  }

  @Test func bothKindsAreInTheTrashGroup() {
    #expect(BackupGroup.of(photo("a", .inServerTrash, .own(RemoteId(high: 0, low: 1)))) == .trash)
    #expect(BackupGroup.of(photo("b", .inServerTrash, .keptInstead(RemoteId(high: 0, low: 2)))) == .trash)
    #expect(!BackupGroup.allCases.map(\.rawValue).contains("needsAttention"), "no group waits for a decision")
  }

  @Test func restoringAsksForEachAssetOnceAndOnlyForWhatIsInTheTrash() {
    let kept = RemoteId(high: 0, low: 7)
    let photos = [
      photo("a", .inServerTrash, .own(RemoteId(high: 0, low: 1))),
      // Two photos the server kept one copy for.
      photo("b", .inServerTrash, .keptInstead(kept)),
      photo("c", .inServerTrash, .keptInstead(kept)),
      // Not synced yet: nothing to ask for.
      photo("d", .inServerTrash, nil),
    ]
    #expect(trashedAssets(photos) == [RemoteId(high: 0, low: 1), kept])
    #expect(trashedAssets([]).isEmpty)
  }

  @Test func eachRowSaysWhichCopyIsInTheTrash() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.trashed(.own(RemoteId(high: 0, low: 1))) == "Deleted on your server")
    #expect(tr.trashed(.keptInstead(RemoteId(high: 0, low: 1))) == "Your server kept another copy instead, and that copy was deleted")
    #expect(tr.short(.video) == "The photo is on your server, its moving part goes next")
    #expect(tr.long(.video) == nil)
  }

  @Test func theToastSaysHowItEnded() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.restored(.restored(1)) == "Restored 1 asset")
    #expect(tr.restored(.restored(3)) == "Restored 3 assets")
    #expect(tr.restored(.failed(away: true)) == tr(S.backup_verify_offline))
    #expect(tr.restored(.failed(away: false)) == tr(S.errors_something_went_wrong))
  }

  @Test(arguments: SayTests.locales.dropFirst())
  func theWordsAreTranslated(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag)), en = StringCatalog.shared.strings(.english)
    for key in [S.backup_restore_from_trash, S.backup_trash_own, S.backup_trash_kept_instead, S.backup_why_video,
                S.backup_lead_device_trash, S.backup_detail_trashed] {
      #expect(tr(key) != en(key), "\(tag) \(key)")
      #expect(!tr(key).isEmpty)
    }
  }
}
