import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization
import Testing
@testable import CoreDevice

/// What lies between a plan that lists photos of this device and their deletion.
struct CheckedDeletionTests {
  final class Server: CopyCheck {
    let state = Mutex<(asked: [DeviceKey: CopyDigest], answer: [DeviceKey: CopyRefusal])>(([:], [:]))
    func refusals(_ copies: [DeviceKey: CopyDigest]) async -> [DeviceKey: CopyRefusal] {
      state.withLock { state in
        state.asked = copies
        return state.answer
      }
    }
  }

  final class Remover: PhotoRemover {
    let state = Mutex<(asked: [Set<DeviceKey>], declines: Bool)>(([], false))
    var asked: [Set<DeviceKey>] { state.withLock { $0.asked } }
    func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
      let declines = state.withLock { state in
        state.asked.append(Set(photos))
        return state.declines
      }
      if declines { throw CocoaError(.userCancelled) }
      return Set(photos)
    }
  }

  private let phone = Phone(), server = Server(), remover = Remover()

  private func deletion(allowed: Bool = true) -> CheckedDeletion {
    CheckedDeletion(phone, phone, server: server, remover: remover, allowed: allowed)
  }

  private func sha1(_ text: String) -> Data { Data(Insecure.SHA1.hash(data: Data(text.utf8))) }

  /// What the app makes is allowed as the switch says; off, it does nothing and asks nobody.
  @Test func offItDoesNothingAndAsksNobody() async {
    let key = DeviceKey(phone.add("a"))
    #expect(CheckedDeletion(phone, phone, server: server, remover: remover).isAllowed == DeviceDeletionSwitch.isOn)
    for deletion in [deletion(allowed: false)] {
      #expect(await deletion.deleteEverywhere([key]).deleted.isEmpty)
      #expect(await deletion.check([key]).sure.isEmpty)
      let version = DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: "")
      #expect(await deletion.remove(CheckedCopies(sure: [key: version])).deleted.isEmpty)
    }
    #expect(remover.asked.isEmpty && phone.state.withLock { $0.opened }.isEmpty)
  }

  @Test func aCopyGoesOnlyWhenItsBytesWereReadNowAndTheServerHasThemNow() async {
    let safe = DeviceKey(phone.add("safe")), missing = DeviceKey(phone.add("missing"))
    server.state.withLock { $0.answer = [missing: .notOnServer] }
    let checked = await deletion().check([safe, missing])
    #expect(server.state.withLock { $0.asked } == [safe: CopyDigest(photo: sha1("bytes of safe")), missing: CopyDigest(photo: sha1("bytes of missing"))])
    #expect(Set(checked.sure.keys) == [safe] && checked.kept == [missing: .notOnServer])
    let gone = await deletion().remove(checked)
    #expect(gone.deleted == [safe] && gone.kept == [missing: .notOnServer] && !gone.declined)
    #expect(remover.asked == [[safe]])
  }

  @Test func aLivePhotosVideoIsReadTooAndOneThatCannotBeReadStays() async {
    let live = DeviceKey(phone.add("live", video: "moving")), cloud = DeviceKey(phone.add("cloud")), gone = DeviceKey("nowhere")
    phone.offload(cloud.localIdentifier)
    let checked = await deletion().check([live, cloud, gone])
    #expect(server.state.withLock { $0.asked } == [live: CopyDigest(photo: sha1("bytes of live"), video: sha1("moving"))])
    #expect(Set(checked.sure.keys) == [live] && checked.kept == [cloud: .inCloud, gone: .gone])
  }

  @Test func oneThatGivesNoBytesStays() async {
    let empty = DeviceKey(phone.add("empty", content: "")), live = DeviceKey(phone.add("live", video: ""))
    let checked = await deletion().check([empty, live])
    #expect(checked.sure.isEmpty && server.state.withLock { $0.asked }.isEmpty)
    #expect(checked.kept[empty] == .unreadable && checked.kept[live] != nil)
  }

  @Test func oneThatWasEditedAfterItWasCheckedStays() async {
    let a = DeviceKey(phone.add("a")), b = DeviceKey(phone.add("b")), c = DeviceKey(phone.add("c"))
    let checked = await deletion().check([a, b, c])
    phone.edit(a.localIdentifier, "other bytes")
    phone.delete(c.localIdentifier)
    let gone = await deletion().remove(checked)
    #expect(gone.deleted == [b] && gone.kept == [a: .differs, c: .gone])
    #expect(remover.asked == [[b]])
  }

  /// With it every frame goes, so each is read and asked about like the cover itself, up to the end.
  @Test func theCoverOfABurstStaysUntilEveryFrameIsSafe() async {
    let ids = phone.burst("cover", "b", "c").map { DeviceKey($0) }
    server.state.withLock { $0.answer = [ids[2]: .notOnServer] }
    let checked = await deletion().check([ids[0], ids[1]])
    #expect(Set(server.state.withLock { $0.asked }.keys) == Set(ids))
    #expect(Set(checked.sure.keys) == [ids[1]] && checked.kept == [ids[0]: .notOnServer])
    server.state.withLock { $0.answer = [:] }
    let safe = await deletion().check([ids[0]])
    #expect(Set(safe.sure.keys) == [ids[0]] && safe.kept.isEmpty)
    phone.edit(ids[2].localIdentifier, "other bytes")
    let gone = await deletion().remove(safe)
    #expect(gone.deleted.isEmpty && gone.kept == [ids[0]: .differs] && remover.asked.isEmpty)
    let again = await deletion().check([ids[0]])
    _ = phone.frames(of: ids[0].localIdentifier, "d")
    #expect(await deletion().remove(again).kept == [ids[0]: .differs], "a frame nobody looked at")
  }

  /// The system's picker gives out a burst's cover alone, and deleting it still takes every frame, also the unseen ones.
  @Test func underLimitedAccessTheCoverOfABurstStays() async {
    let ids = phone.burst("cover", "b", "c"), cover = DeviceKey(ids[0]), a = DeviceKey(phone.add("a"))
    phone.change { state in for id in ids.dropFirst() { state.photos[id]?.isPicked = false } }
    let safe = await deletion().check([cover])
    #expect(Set(safe.sure.keys) == [cover])
    phone.access(.limited)
    // Also one that was checked while all could be seen.
    let gone = await deletion().remove(safe)
    #expect(gone.deleted.isEmpty && gone.kept == [cover: .unreadable] && remover.asked.isEmpty)
    let checked = await deletion().check([cover, a])
    #expect(Set(checked.sure.keys) == [a] && checked.kept == [cover: .unreadable])
  }

  @Test func deletingEverywhereNeedsNoCheckAndDecliningIsSaid() async {
    let a = DeviceKey(phone.add("a"))
    #expect(await deletion().deleteEverywhere([a]).deleted == [a])
    #expect(server.state.withLock { $0.asked }.isEmpty)
    remover.state.withLock { $0.declines = true }
    let declined = await deletion().deleteEverywhere([a])
    #expect(declined.declined && declined.deleted.isEmpty)
  }

  /// The phone's index still lists a copy that is gone from Photos: it is already removed, nobody is asked about it, and the
  /// server's half goes on. Only a copy that is still there can be declined.
  @Test func aCopyAlreadyGoneIsRemovedWithoutAskingAndIsNoRefusal() async {
    let gone = DeviceKey(phone.add("gone")), here = DeviceKey(phone.add("here"))
    phone.delete(gone.localIdentifier)
    let alone = await deletion().deleteEverywhere([gone])
    #expect(alone.deleted == [gone] && !alone.declined)
    #expect(remover.asked.isEmpty, "nothing to ask the system about")
    let both = await deletion().deleteEverywhere([gone, here])
    #expect(both.deleted == [gone, here] && !both.declined)
    #expect(remover.asked == [[here]])
    remover.state.withLock { $0.declines = true }
    let declined = await deletion().deleteEverywhere([gone, here])
    #expect(declined.declined && declined.deleted.isEmpty, "declining the one that is there declines them all")
  }

  @Test func aPhotoIsWrittenAsItIsNowAndNothingAfterItFails() async throws {
    let id = phone.add("a", video: "moving")
    phone.edit(id, "the edit")
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("export-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: folder) }
    let export = PhotoExport(phone)
    try await export.write(DeviceKey(id), video: false, to: folder.appendingPathComponent("a.jpg")) { _ in }
    try await export.write(DeviceKey(id), video: true, to: folder.appendingPathComponent("a.mov")) { _ in }
    #expect(try Data(contentsOf: folder.appendingPathComponent("a.jpg")) == Data("the edit".utf8))
    #expect(try Data(contentsOf: folder.appendingPathComponent("a.mov")) == Data("moving".utf8))
    await #expect(throws: PhotoReadError.gone) {
      try await export.write(DeviceKey("nowhere"), video: false, to: folder.appendingPathComponent("b.jpg")) { _ in }
    }
  }
}
