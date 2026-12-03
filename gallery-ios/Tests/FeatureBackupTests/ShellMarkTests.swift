@testable import FeatureBackup
import Testing
import UIDesign

/// The header's picture never shows a check while something fails, and never says less than the backup screens do.
struct ShellMarkTests {
  @Test func whatFailsNeedsLookingAtInTheHeader() {
    let cases: [(FeatureBackup.BackupMark, UIDesign.BackupMark)] = [
      (.off, .off), (.working(0.5), .working), (.working(nil), .working), (.waiting, .waiting), (.attention, .attention),
      (.failing, .attention), (.done, .done),
    ]
    for (mark, shown) in cases { #expect(mark.shown == shown, "\(mark)") }
  }
}
