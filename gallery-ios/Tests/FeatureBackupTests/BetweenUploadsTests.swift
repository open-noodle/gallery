import CoreAPI
import CoreModel
@testable import FeatureBackup
import Testing

/// Between two uploads the page keeps the last ones for a moment while more can go, so nothing below them moves (issue 1419).
struct BetweenUploadsTests {
  private func up(_ name: String) -> RunningUpload {
    RunningUpload(device: DeviceKey(name), row: nil, name: name, kind: .manual, step: .sending, sent: 100, total: 100, speed: 50)
  }

  private func status(_ running: [RunningUpload], ready: Int = 0, inCloud: Int = 0, reason: BackupReason? = nil) -> BackupStatus {
    var totals = BackupTotals()
    totals.waiting = ready + inCloud
    totals.inCloud = inCloud
    return BackupStatus(
      sentence: .uploading(left: ready + inCloud), reason: reason, photos: nil, videos: nil, totals: totals, onlyPicked: false,
      running: running, checkedAt: nil, held: [])
  }

  @Test func theLastUploadsStayWhileTheNextIsBeingPicked() {
    var b = BetweenUploads()
    #expect(b.show(status([up("a")], ready: 3), now: 0).status.running.map(\.name) == ["a"])
    let held = b.show(status([], ready: 2), now: 1000)
    #expect(held.status.running.map(\.name) == ["a"], "a stays on the page")
    #expect(held.status.running.first?.speed == 0, "with no speed: nothing is being sent")
    #expect(held.askAgainAt == 1000 + BetweenUploads.hold)
    #expect(b.show(status([up("b")], ready: 1), now: 1500).status.running.map(\.name) == ["b"], "the next replaces it")
  }

  @Test func theHoldEnds() {
    var b = BetweenUploads()
    _ = b.show(status([up("a")], ready: 3), now: 0)
    _ = b.show(status([], ready: 2), now: 1000)
    #expect(b.show(status([], ready: 2), now: 2000).status.running.map(\.name) == ["a"], "still within the hold")
    let after = b.show(status([], ready: 2), now: 1000 + BetweenUploads.hold)
    #expect(after.status.running.isEmpty)
    #expect(after.askAgainAt == nil)
  }

  @Test func anICloudPhotoStillToComeHoldsToo() {
    var b = BetweenUploads()
    _ = b.show(status([up("a")], inCloud: 2), now: 0)
    #expect(b.show(status([], inCloud: 2), now: 100).status.running.map(\.name) == ["a"])
  }

  @Test func nothingIsHeldWhenNothingMoreCanGo() {
    var b = BetweenUploads()
    _ = b.show(status([up("a")], ready: 1), now: 0)
    #expect(b.show(status([]), now: 100).status.running.isEmpty, "the backup is done: said at once")
    _ = b.show(status([up("a")], ready: 3), now: 200)
    #expect(b.show(status([], ready: 2, reason: .noWiFi), now: 300).status.running.isEmpty, "stopped: said at once")
  }

  @Test func nothingShownNothingHeld() {
    var b = BetweenUploads()
    let shown = b.show(status([], ready: 2), now: 0)
    #expect(shown.status.running.isEmpty)
    #expect(shown.askAgainAt == nil)
  }
}
