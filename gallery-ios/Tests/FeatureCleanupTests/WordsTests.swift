@testable import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureCleanup

/// The words of the trash question (`cleanup_trash_confirm_test`) and of the series button, the details' camera line.
struct WordsTests {
  let words = CleanupWords(StringCatalog.shared.strings(.english))

  @Test func nothingToConfirmAsksNothing() {
    #expect(words.confirmation(CleanupTrashCheck(trashCount: 3, inSpaces: 0, external: 0, trashEnabled: true)) == nil)
    #expect(words.confirmation(CleanupTrashCheck(trashCount: 0, inSpaces: 0, external: 0, trashEnabled: false)) == nil)
  }

  @Test func trashOnSpacesThenExternal() {
    let space = words.confirmation(CleanupTrashCheck(trashCount: 2, inSpaces: 1, external: 0, trashEnabled: true))
    #expect(space?.title == nil && space?.button == "Trash")
    #expect(space?.message == "1 photo is also in a shared space. Trashing removes it for space members too.")
    let external = words.confirmation(CleanupTrashCheck(trashCount: 2, inSpaces: 0, external: 2, trashEnabled: true))
    #expect(external?.message.hasPrefix("2 photos are from an external library.") == true)
    let both = words.confirmation(CleanupTrashCheck(trashCount: 2, inSpaces: 2, external: 1, trashEnabled: true))
    #expect(both?.message.hasPrefix("2 photos are also in a shared space.") == true)
    #expect(both?.message.contains(" 1 photo is from an external library.") == true)
  }

  @Test func trashOffIsAPermanentDeleteWithTheOtherSentencesAdded() {
    let check = words.confirmation(CleanupTrashCheck(trashCount: 3, inSpaces: 1, external: 1, trashEnabled: false))
    #expect(check?.title == "Permanently delete" && check?.button == "Permanently delete")
    #expect(check?.message.hasPrefix(
      "The trash is turned off on this server, so these 3 photos are deleted permanently. This cannot be undone. "
        + "1 photo is also in a shared space and will be removed for space members too.") == true)
    #expect(check?.message.hasSuffix("no space is freed.") == true)
  }

  @Test func theSeriesButtonSaysWhatItDoes() {
    #expect(words.outcome(CleanupOutcome(kind: .keepTrash, keep: 1, trash: 5)) == "Keep 1 · Trash 5")
    #expect(words.outcome(CleanupOutcome(kind: .keepAll, keep: 6, trash: 0)) == "Keep all 6")
    #expect(words.outcome(CleanupOutcome(kind: .trashAll, keep: 0, trash: 6)) == "Trash all 6")
    #expect(words.outcome(CleanupOutcome(kind: .stack, keep: 6, trash: 0)) == "Stack 6")
    #expect(words.outcome(CleanupOutcome(kind: .dismiss, keep: 2, trash: 0)) == "Not duplicates")
    #expect(words.outcome(CleanupOutcome(kind: .refused, keep: 0, trash: 2)) == "Keep at least one copy")
  }

  @Test func datesAreWallClockAndYearsAreNotGrouped() {
    let asset = CleanupAsset(id: "x", localDateTime: "1500-08-15T09:05:00.000Z")
    #expect(CleanupWords.day(asset) == CalendarDay(year: 1500, month: 8, day: 15))
    #expect(words.taken(asset).time == "9:05\u{202F}AM")
    #expect(words.yearLine(2019, today: CalendarDay(year: 2026, month: 1, day: 1)) == "2019 · 7 years ago")
    #expect(words.monthDay(229, long: true) == "February 29")
    #expect(words.duration(75) == "1:15")
  }

  @Test func failuresSayHowMuchWentThrough() {
    var applied = CleanupApplied(status: .failed)
    #expect(words.failure(applied) == "Could not apply your marks. They are still marked.")
    applied.ids = ["a", "b"]
    #expect(words.failure(applied) == "2 photos were applied before an error. The rest are still marked.")
    #expect(words.failure(CleanupApplied(status: .lookupFailed)) == "Could not check the photos before trashing. Nothing was changed.")
  }

  @Test func theCameraLineLeavesOutWhatIsSaidTwice() {
    #expect(CleanupServerFigures.camera(make: "Canon", model: "Canon EOS R5") == "Canon EOS R5")
    #expect(CleanupServerFigures.camera(make: "FUJIFILM", model: "X100V") == "FUJIFILM X100V")
    #expect(CleanupServerFigures.camera(make: nil, model: nil) == nil)
    #expect(CleanupServerFigures.exposure(fNumber: 2.8, time: "1/250", focal: 23, iso: 400) == "ƒ/2.8 · 1/250 · 23 mm · ISO 400")
  }
}
