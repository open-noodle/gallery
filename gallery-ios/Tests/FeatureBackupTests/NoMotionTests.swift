import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureBackup

/// Live Photos whose motion cannot be read on this device: the status says they need the user, as it
/// does for photos that could not be read, and a card of their own says what it is and leads to them.
struct NoMotionTests {
  private func situation(_ totals: BackupTotals, reason: BackupReason? = nil, checkedAt: Int64? = SayTests.now - 60_000)
    -> Situation
  {
    SayTests.situation(totals, reason: reason, checkedAt: checkedAt)
  }

  @Test func theyNeedTheUserAndAreNotBackedUp() {
    let said = say(situation(SayTests.totals(backedUp: 8, noMotion: 2)))
    #expect(said.kind == .noMotion && said.count == 2 && said.safe == 8)
    #expect(said.kind.tone == .warn && !said.kind.isSuccess)
    #expect(mark(said) == .attention, "the account picture's \"!\"")
    #expect(said.remedy == nil, "what there is to do is on their card")
  }

  /// What failed is said first: it has a list of its own, with "Try all".
  @Test func whatFailedIsSaidFirst() {
    #expect(say(situation(SayTests.totals(backedUp: 7, unreadable: 1, noMotion: 2))).kind == .failed)
    #expect(say(situation(SayTests.totals(backedUp: 6, waiting: 2, noMotion: 2))).kind == .queued)
    #expect(say(situation(SayTests.totals(backedUp: 7, trash: 1, noMotion: 2))).kind == .noMotion, "before the trash, which is fine")
  }

  @Test func awayTheyAreStillLeft() {
    let said = say(situation(SayTests.totals(backedUp: 8, noMotion: 2), reason: .serverUnreachable))
    #expect(said.kind == .awayWaiting && said.count == 2)
  }

  @Test func theyAreInNoGroupTheirCardShowsThem() {
    let photo = StandingPhoto(
      device: DeviceKey("a"), row: RowKey(low: 1), name: "a", createdAt: 0, sha1: nil, standing: .noMotion, reason: nil)
    #expect(BackupGroup.of(photo) == nil)
    let totals = SayTests.totals(backedUp: 8, noMotion: 2)
    #expect(BackupGroup.allCases.allSatisfy { count($0, totals) == 0 })
  }

  @Test func theWordsSayWhatItIsAndWhatEachChoiceDoes() {
    let tr = StringCatalog.shared.strings(.english)
    let said = say(situation(SayTests.totals(backedUp: 8, noMotion: 2)))
    #expect(tr.sentence(said, SayTests.now) == "2 photos need your attention")
    #expect(tr.count(S.backup_no_motion_title, 1) == "The motion part of 1 Live Photo can't be read")
    #expect(tr.count(S.backup_no_motion_title, 3) == "The motion part of 3 Live Photos can't be read")
    #expect(tr(S.backup_without_motion) == "Back up without motion")
    #expect(tr(S.backup_try_again) == "Try again")
    #expect(tr(S.backup_keep_off) == "Don't upload again", "leaving out is the choice there is already")
    #expect(tr.chosen(.withoutMotion(2)) == "2 photos will be backed up without motion")
    #expect(tr.chosen(.retried(2)) == "Trying again")
    let text = tr(S.backup_no_motion_text)
    #expect(text.contains("iCloud"), "it says what it is not")
  }

  static let keys = [S.backup_no_motion_short, S.backup_no_motion_text, S.backup_without_motion, S.backup_no_motion_on_server, S.backup_no_motion_page]

  @Test(arguments: SayTests.locales.dropFirst())
  func theWordsAreTranslated(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag)), en = StringCatalog.shared.strings(.english)
    for key in Self.keys { #expect(tr(key) != en(key) && !tr(key).isEmpty && !tr(key).contains("{"), "\(tag) \(key)") }
    for key in [S.backup_no_motion_title, S.backup_without_motion_count] {
      let text = tr.count(key, 3)
      #expect(text != en.count(key, 3) && text.contains("3") && !text.contains("{"), "\(tag) \(key)")
    }
  }
}
