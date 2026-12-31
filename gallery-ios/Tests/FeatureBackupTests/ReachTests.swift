import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureBackup

/// The line that says how far back the backup is: when it is there, and that it claims nothing of other photos.
struct ReachTests {
  /// Noon of 15 November 2026 in UTC: November everywhere.
  static let november: Int64 = 1_794_744_000_000

  private func line(_ s: Situation) -> Reach? {
    var s = s
    s.status?.newestLeft = Self.november
    return reach(say(s), s.status)
  }

  @Test(arguments: SayTests.table)
  func itIsThereOnlyWhilePhotosAreLeftThatGoByThemselves(_ name: String, _ s: Situation, _ kind: Case) {
    let working: Set<Case> = [.uploading, .handed, .preparing]
    let next: Set<Case> = [
      .deviceFull, .localNetwork, .newNetwork, .awayWaiting, .awaySince, .serverTrouble, .quotaFull, .wiFi, .partWiFi, .stale, .queued,
      .inCloud,
    ]
    let wanted: Reach? = working.contains(kind) ? .working(Self.november) : next.contains(kind) ? .next(Self.november) : nil
    #expect(line(s) == wanted, "\(name)")
  }

  /// The page still holds the last photo, or the run is not over: a video that waits for Wi-Fi is not what it works through.
  @Test func whereOnlyWhatWaitsIsLeftItIsNext() {
    for totals in [SayTests.totals(backedUp: 8, waiting: 2), SayTests.totals(backedUp: 8, waiting: 2, hashing: 2)] {
      for running in [[], [SayTests.sending]] {
        var s = SayTests.situation(totals, running: running)
        s.status?.videos = .noWiFi
        s.status?.newestLeftWaits = true
        #expect(line(s) == .next(Self.november))
      }
    }
  }

  /// With nothing left, or left only what failed or waits for the user, the engine names no photo.
  @Test func withNothingLeftThereIsNoLine() {
    let s = SayTests.situation(SayTests.totals(backedUp: 8, waiting: 2), running: [SayTests.sending])
    #expect(reach(say(s), s.status) == nil)
  }

  @Test func ofAPhotoWithoutADateNothingIsSaid() {
    var s = SayTests.situation(SayTests.totals(backedUp: 8, waiting: 2), running: [SayTests.sending])
    s.status?.newestLeft = 0
    #expect(reach(say(s), s.status) == nil)
  }

  @Test func theWords() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.reach(.working(Self.november)) == "Working through November 2026")
    #expect(tr.reach(.next(Self.november)) == "Next up: November 2026")
    #expect(StringCatalog.shared.strings(AppLocale("de")).reach(.working(Self.november)) == "Gerade dran: November 2026")
    // Months stand by themselves there, not as in a date.
    #expect(StringCatalog.shared.strings(AppLocale("pl")).reach(.working(Self.november)) == "Teraz: listopad 2026")
    #expect(StringCatalog.shared.strings(AppLocale("ru")).reach(.working(Self.november)).hasPrefix("Сейчас: ноябрь 2026"))
  }
}
