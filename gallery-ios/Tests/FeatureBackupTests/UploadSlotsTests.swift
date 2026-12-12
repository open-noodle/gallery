import CoreAPI
import CoreModel
@testable import FeatureBackup
import Testing

struct UploadSlotsTests {
  private func up(_ name: String, sent: Int64 = 0) -> RunningUpload {
    RunningUpload(device: DeviceKey(name), row: nil, name: name, kind: .manual, step: .sending, sent: sent, total: 100)
  }

  private func rows(_ s: UploadSlots) -> [String] { s.slots.map { $0.upload.name + ($0.isDone ? " done" : "") } }

  /// An upload that ends keeps its row, finished, until the next one takes it: the rows never move under the reader.
  @Test func uploadsKeepTheirRowsAndTheNextTakesAFinishedOne() {
    var s = UploadSlots()
    s.show([up("a"), up("b")])
    #expect(rows(s) == ["a", "b"])
    s.show([up("b", sent: 50)])
    #expect(rows(s) == ["a done", "b"], "a is done and stays where it was")
    #expect(s.slots[1].upload.sent == 50, "b is the latest of itself")
    s.show([up("b"), up("c")])
    #expect(rows(s) == ["c", "b"], "c takes a's row, b keeps its own")
    s.show([up("b"), up("c"), up("d")])
    #expect(rows(s) == ["c", "b", "d"], "a third at once: one row more")
    s.show([up("e")])
    #expect(rows(s) == ["e", "b done", "d done"])
    #expect(s.slots.map(\.id) == [0, 1, 2], "rows keep who they are")
  }

  @Test func nothingOnItsWayIsNoRows() {
    var s = UploadSlots()
    s.show([up("a")])
    s.show([])
    #expect(s.slots.isEmpty)
  }
}
