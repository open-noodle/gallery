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
                S.backup_lead_device_trash, S.backup_detail_trashed_ios, S.backup_group_kept_off, S.backup_group_kept_off_sub,
                S.backup_lead_kept_off, S.backup_keep_off, S.backup_allow_again, S.backup_allow_all_again] {
      #expect(tr(key) != en(key), "\(tag) \(key)")
      #expect(!tr(key).isEmpty)
    }
    for outcome: ChoiceOutcome in [.keptOff(3), .allowed(3)] {
      #expect(tr.chosen(outcome) != en.chosen(outcome) && tr.chosen(outcome).contains("3"), "\(tag) \(outcome)")
    }
    var said = Said(.some)
    said.keptOff = 2
    #expect(tr.detail(said, 0, carriesOn: false)?.contains("2") == true, "\(tag)")
  }

  // Kept off the server

  @Test func whatIsKeptOffHasAGroupOfItsOwnWithItsCount() {
    #expect(BackupGroup.of(photo("a", .keptOff, nil)) == .keptOff)
    var totals = BackupTotals()
    totals.keptOff = 4
    #expect(count(.keptOff, totals) == 4 && count(.trash, totals) == 0)
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.title(.keptOff) == "Kept off the server")
    #expect(tr.chosen(.keptOff(1)) == "1 photo is no longer uploaded")
    #expect(tr.chosen(.allowed(2)) == "2 photos will be backed up again")
    #expect(tr.chosen(.failed) == tr(S.errors_something_went_wrong))
  }

  /// Kept off is as the user wanted: nothing to look at, and no claim that all of them are on the server.
  @Test func whatIsKeptOffIsNeitherAWarningNorBackedUp() {
    var totals = SayTests.totals(backedUp: 9)
    totals.keptOff = 1
    let said = say(SayTests.situation(totals))
    #expect(said.kind == .some && said.kind.tone == .good)
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.sentence(said, SayTests.now) == "9 photos are backed up")
    #expect(tr.detail(said, SayTests.now, carriesOn: false) == "One more is kept off the server, as you chose.")
    #expect(said.progress == 1)
    totals.keptAsDuplicate = 2
    totals.backedUp = 7
    #expect(tr.detail(say(SayTests.situation(totals)), SayTests.now, carriesOn: false)
      == "2 more are kept as other copies. One more is kept off the server, as you chose.")
  }
}
