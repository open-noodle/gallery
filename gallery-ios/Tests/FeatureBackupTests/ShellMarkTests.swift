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

  /// Cleanup moves photos to the server's trash: that is no trouble, and the picture has no "!" for it.
  @Test func photosInTheServersTrashAreNoTrouble() {
    var said = Said(.trashed)
    said.count = 5
    #expect(mark(said) == nil, "no \"!\", and no check that would say they are backed up")
  }
}
