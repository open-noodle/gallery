import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
import UIDesign
import UITimeline
@testable import FeatureEditor

/// Where Edit is offered (Flutter's `edit_action_test.dart`) and the selection's rotation (Gallery's batch rotate).
@MainActor struct EditorEntryTests {
  typealias F = EditorFixtures

  static func row(_ n: UInt64, owner: RemoteId? = F.me, video: Bool = false, ms: Int64? = nil) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: Int64(n)), remote: RemoteId(high: 4, low: n))!, createdAt: 0)
    r.owner = owner
    r.isVideo = video
    r.durationMs = ms
    return r
  }

  @Test func offeredForTheOwnersStillPhoto() {
    let server = EditorServerFake(F.asset())
    let entry = EditorEntry(F.services(server).0)
    #expect(entry.offers(Self.row(1)))
    var live = Self.row(2)
    live.motion = RemoteId(high: 9, low: 9)
    #expect(!entry.offers(live), "not a Live Photo")
    var gif = Self.row(3)
    gif.isAnimated = true
    #expect(!entry.offers(gif), "not an animated image")
    var device = ViewerRow(ref: AssetRef(row: RowKey(low: 7), device: DeviceKey("d"))!, createdAt: 0)
    device.owner = nil
    #expect(!entry.offers(device), "not a photo only on this device")
    #expect(entry.offers(Self.row(4, video: true, ms: 5000)) && !entry.offers(Self.row(5, video: true, ms: 1500)))
    #expect(server.calls.isEmpty, "the owner's photos ask nothing")
  }

  @Test func hiddenWhenTheServerPredatesEdits() {
    let flags = F.Flags()
    flags.support = EditorSupport(.stock, version: (2, 5, 9, nil), declaredSyncTypes: nil)
    let entry = EditorEntry(F.services(EditorServerFake(F.asset()), flags).0)
    #expect(!entry.offers(Self.row(1)))
    flags.support = EditorSupport(.stock, version: (3, 4, 2, nil), declaredSyncTypes: nil)
    #expect(!entry.offers(Self.row(2, video: true, ms: 9000)), "stock Immich trims nothing")
    #expect(entry.offers(Self.row(3)))
  }

  /// A space's editor gets Edit once the server says so; the viewer is refreshed then.
  @Test func somebodyElsesPhotoAsksTheServerOnce() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.editable = [RemoteId(high: 4, low: 1)] }
    let entry = EditorEntry(F.services(server).0)
    var told: [RemoteId] = []
    entry.onKnown = { told.append($0) }
    let theirs = Self.row(1, owner: F.other), partner = Self.row(2, owner: F.other)
    #expect(!entry.offers(theirs) && !entry.offers(partner), "not before the server said so")
    _ = entry.offers(theirs)
    await until { told == [RemoteId(high: 4, low: 1)] }
    #expect(entry.offers(theirs) && !entry.offers(partner))
    #expect(server.calls == ["editable 1", "editable 1"], "once per photo")
  }

  @Test func stockImmichNeverAsks() {
    let flags = F.Flags()
    flags.support = EditorSupport(edits: true)
    let server = EditorServerFake(F.asset())
    let entry = EditorEntry(F.services(server, flags).0)
    #expect(!entry.offers(Self.row(1, owner: F.other)))
    #expect(server.calls.isEmpty)
  }

  @Test func theViewersItemIsEditFirstAndOpensTheEditor() {
    let entry = EditorEntry(F.services(EditorServerFake(F.asset())).0)
    var opened: [RowKey] = []
    let item = EditorItems.edit(entry) { opened.append($0.ref.row) }
    #expect(item.id == .edit && item.needsServer)
    let mine = ViewerSubject(key: RowKey(low: 1), row: Self.row(1), context: ViewerActionContext(.remoteOnly))
    let theirs = ViewerSubject(key: RowKey(low: 2), row: Self.row(2, owner: F.other), context: ViewerActionContext(.remoteOnly))
    #expect(item.shows(mine) && !item.shows(theirs))
  }

  // MARK: Batch rotation

  @Test func aSelectionIsRotatedPhotoByPhoto() async {
    let mine = Self.row(1), spaceEditors = Self.row(2, owner: F.other), partners = Self.row(3, owner: F.other)
    let video = Self.row(4, video: true, ms: 9000)
    let server = EditorServerFake(F.asset())
    server.set {
      $0.editable = [spaceEditors.ref.remote!]
      $0.editsOf[mine.ref.remote!] = EditList([.crop(PixelRect(x: 0, y: 0, width: 9, height: 9)), .rotate(270)])
      $0.editsOf[spaceEditors.ref.remote!] = EditList([])
    }
    let (services, toasts) = F.services(server)
    let batch = BatchRotation(services)
    let outcome = await batch.rotate([mine, spaceEditors, partners, video], quarterTurns: 1)
    #expect(outcome == BatchRotation.Outcome(rotated: 2, failed: 0, skipped: 2))
    #expect(server.calls == [
      "editable 2", "edits", "setEdits [CoreModel.AssetEdit.crop(CoreModel.PixelRect(x: 0, y: 0, width: 9, height: 9))]",
      "edits", "setEdits [CoreModel.AssetEdit.rotate(90)]",
    ])
    let tr = StringCatalog.shared.strings(.english)
    #expect(toasts.current?.text == tr(S.rotated_count, ["count": 2]) + "\n" + tr(S.assets_skipped_not_editable, ["count": 2]))
  }

  @Test func whatCannotBeRotatedIsCountedAndLeftAsItWas() async {
    let a = Self.row(1), b = Self.row(2), c = Self.row(3)
    let server = EditorServerFake(F.asset())
    server.set {
      $0.editsOf[a.ref.remote!] = EditList([.rotate(180)], hasUnknown: true)
      $0.editsOf[b.ref.remote!] = EditList([.rotate(90)])
      $0.editsOf[c.ref.remote!] = EditList([.rotate(270)])
      $0.refuse["setEdits"] = .validation("Editing panorama images is not supported")
    }
    let (services, toasts) = F.services(server)
    let outcome = await BatchRotation(services).rotate([a, b, c], quarterTurns: 1)
    #expect(outcome == BatchRotation.Outcome(rotated: 1, failed: 2, skipped: 0))
    #expect(!server.calls.contains { $0.hasPrefix("setEdits [CoreModel.AssetEdit.rotate(270)]") }, "an unknown edit is never replaced")
    #expect(server.calls.last == "removeEdits", "a full turn is sent as a removal")
    let tr = StringCatalog.shared.strings(.english)
    #expect(toasts.current?.text == tr(S.rotated_count, ["count": 1]) + "\n" + tr(S.rotate_error))
  }

  @Test func offlineNothingIsRotated() async {
    let flags = F.Flags()
    flags.offline = true
    let server = EditorServerFake(F.asset())
    let outcome = await BatchRotation(F.services(server, flags).0).rotate([Self.row(1)], quarterTurns: 3)
    #expect(outcome == BatchRotation.Outcome() && server.calls.isEmpty)
  }

  @Test func stockImmichRotatesOnlyTheOwners() async {
    let flags = F.Flags()
    flags.support = EditorSupport(edits: true)
    let server = EditorServerFake(F.asset())
    let outcome = await BatchRotation(F.services(server, flags).0).rotate([Self.row(1), Self.row(2, owner: F.other)], quarterTurns: 2)
    #expect(outcome.rotated == 1 && outcome.skipped == 1 && !server.calls.contains { $0.hasPrefix("editable") })
  }
}
