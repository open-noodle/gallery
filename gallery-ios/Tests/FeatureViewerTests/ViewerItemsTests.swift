import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
import UITimeline
@testable import FeatureViewer

/// What sits where, and that nothing is shown that nobody does (15.8, 15.9; `action_button_utils_test.dart`).
struct ViewerBarsTests {
  private func context(_ photo: ViewerActionContext.Photo = .remoteWithDeviceCopy, _ f: (inout ViewerActionContext) -> Void = { _ in }) -> ViewerActionContext {
    var c = ViewerActionContext(photo)
    c.isOwner = true
    c.origin = .other
    f(&c)
    return c
  }

  private static let everything: Set<ViewerItemID> = Set(ViewerBars.inMenu).union(ViewerBars.underAdd).union([.favorite])

  private func bars(
    _ kind: ViewerSurfaceKind = .normal, _ c: ViewerActionContext, readOnly: Bool = false, has: Set<ViewerItemID> = everything
  ) -> ViewerBars { ViewerBars(kind, c, readOnly: readOnly) { has.contains($0) } }

  @Test func theBarIsThePrototypes() {
    let b = bars(.normal, context())
    #expect(b.bar == [.item(.action(.share)), .item(.favorite), .info, .add, .item(.action(.delete))])
    #expect(b.add == [.addTo, .action(.archive), .action(.moveToLockFolder)])
  }

  @Test func theMenuHoldsTheRestEditFirst() {
    let b = bars(.normal, context { $0.album = .init(isShared: true, isActivityEnabled: true); $0.isStacked = true; $0.troubleshooting = true })
    let rest: [ViewerAction] = [
      .openInfo, .likeActivity, .shareLink, .cast, .setAlbumCover, .similarPhotos, .setProfilePicture, .viewInTimeline, .slideshow,
      .openInBrowser, .unstack, .removeFromAlbum, .deleteLocal, .advancedInfo
    ]
    let menu: [ViewerItemID] = [.edit, .spatialScene] + rest.map { .action($0) }
    // A space's cover stands beside an album's; whoever registers it says whether it shows.
    #expect(b.menu == menu.flatMap { $0 == .action(.setAlbumCover) ? [$0, .spaceCover] : [$0] })
  }

  @Test func nothingIsOfferedTwiceAndArchiveAndLockOnlyUnderAdd() {
    for kind in [ViewerSurfaceKind.normal, .trash, .locked] {
      for photo in ViewerActionContext.Photo.allCases {
        for owner in [true, false] {
          let b = bars(kind, context(photo) { $0.isOwner = owner; $0.isInLockedView = kind == .locked; $0.origin = kind == .trash ? .trash : .other })
          let items = b.bar.compactMap { if case .item(let id) = $0 { id } else { nil } }
          let all = items + b.add + b.menu
          #expect(Set(all).count == all.count)
          let misplaced = b.menu.filter { ViewerBars.underAdd.contains($0) }
          if kind == .normal { #expect(misplaced.isEmpty) }
        }
      }
    }
  }

  @Test func theTrash() {
    let b = bars(.trash, context { $0.origin = .trash; $0.isStacked = true })
    #expect(b.bar == [.item(.action(.restoreTrash)), .info, .item(.action(.delete))])
    #expect(b.add.isEmpty)
    for gone in [ViewerItemID.edit, .action(.upload), .action(.unstack), .action(.archive), .addTo, .action(.viewInTimeline)] {
      #expect(!b.menu.contains(gone), "\(gone)")
    }
  }

  @Test func theLockedFolderShowsShareAndTheMenuOnly() {
    let b = bars(.locked, context { $0.isInLockedView = true; $0.origin = .locked })
    #expect(b.bar == [.item(.action(.share))] && b.add.isEmpty)
    #expect(b.menu.contains(.action(.removeFromLockFolder)) && b.menu.contains(.action(.delete)) && !b.menu.contains(.edit))
    #expect(!b.menu.contains(.addTo))
    for gone in [ViewerAction.shareLink, .download, .moveToLockFolder, .archive, .setProfilePicture, .openInBrowser] {
      #expect(!b.menu.contains(.action(gone)), "\(gone)")
    }
  }

  @Test func readOnlyNothingCanBeDone() { #expect(bars(.normal, context(), readOnly: true) == ViewerBars(.normal, context(), readOnly: true) { _ in false }) }

  @Test func whatNobodyRegisteredIsNotShown() {
    let b = bars(.normal, context(), has: [])
    #expect(b.bar == [.info] && b.add.isEmpty && b.menu == [.action(.openInfo)], "the details are this slice's")
    let one = bars(.normal, context(), has: [.action(.share)])
    #expect(one.bar == [.item(.action(.share)), .info])
  }

  @Test func whatTheRulesForbidIsNotShownWhoeverRegisteredIt() {
    let theirs = bars(.normal, context(.remoteOnly) { $0.isOwner = false })
    #expect(theirs.add == [.addTo] && !theirs.menu.contains(.action(.setProfilePicture)) && theirs.menu.contains(.action(.download)))
    let device = bars(.normal, context(.deviceOnly))
    #expect(device.menu.contains(.action(.upload)) && !device.menu.contains(.action(.shareLink)))
    #expect(bars(.normal, context { $0.isArchived = true }).add.contains(.action(.unarchive)))
  }

  /// Each action has one place, and the order of the menu is that of 15.9.
  @Test func everyActionHasAPlace() {
    for a in ViewerAction.allCases {
      let id = ViewerItemID.action(a)
      #expect(ViewerBars.inMenu.contains(id) != ViewerBars.underAdd.contains(id), "\(a)")
    }
    // Edit, Spatial Scene, a space's cover and Add to.
    #expect(ViewerBars.inMenu.count + ViewerBars.underAdd.count == ViewerAction.allCases.count + 4)
  }
}

/// The words of the details (15.6).
struct DetailsTextTests {
  private let text = DetailsText(StringCatalog.shared.strings(AppLocale("en")), locale: Locale(identifier: "en_GB"))

  private func row(_ createdAt: Int64, local: Int64? = nil) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: RemoteId(high: 1, low: 1))!, createdAt: createdAt)
    r.localDateTime = local
    return r
  }

  private func facts(_ f: (inout PhotoDetails) -> Void) -> PhotoDetails {
    var p = PhotoDetails()
    f(&p)
    return p
  }

  // 2025-07-01T12:34:56Z
  private let noon: Int64 = 1_751_373_296_000

  @Test func theFilesOwnTimeInTheZoneItNames() {
    let m = DetailsText.moment(row(0), facts { $0.takenAt = noon; $0.timeZone = "Asia/Hong_Kong" })
    #expect(m.offset == 8 * 3600 && text.time(m) == "20:34")
    let london = TimeZone(identifier: "Europe/London")!
    #expect(
      text.date(m, here: london) == "Tue, 1 Jul 2025  ·  20:34 GMT+08:00" || text.date(m, here: london) == "Tue 1 Jul 2025  ·  20:34 GMT+08:00",
      "\(text.date(m, here: london))")
    #expect(DetailsText.moment(row(0), facts { $0.takenAt = noon; $0.timeZone = "UTC-03:30" }).offset == -12600)
    #expect(DetailsText.moment(row(0), facts { $0.takenAt = noon; $0.timeZone = "nowhere" }).offset == 0)
    #expect(DetailsText.moment(row(0), facts { $0.takenAt = noon }).offset == 0)
  }

  @Test func zonesAsCamerasWriteThem() {
    #expect(DetailsText.zone("UTC+8")?.secondsFromGMT() == 28800 && DetailsText.zone("utc+05:45")?.secondsFromGMT() == 20700)
    #expect(DetailsText.zone("UTC")?.secondsFromGMT() == 0 && DetailsText.zone("GMT-1")?.secondsFromGMT() == -3600)
    #expect(DetailsText.zone("UTC+99:99") == nil && DetailsText.zone("UTC+") == nil && DetailsText.zone("") == nil)
  }

  @Test func withoutFactsTheServersClockAndElseTheViewersOwn() {
    let m = DetailsText.moment(row(noon, local: noon + 7_200_000), nil)
    #expect(m.offset == 7200 && text.time(m) == "14:34")
    let here = DetailsText.moment(row(noon), nil, here: TimeZone(secondsFromGMT: -3600)!)
    #expect(here.offset == -3600 && text.time(here) == "11:34")
  }

  @Test func timesAreTheRegions() {
    let us = DetailsText(StringCatalog.shared.strings(AppLocale("en")), locale: Locale(identifier: "en_US"))
    let m = DetailsText.moment(row(noon, local: noon), nil)
    #expect(us.time(m).hasPrefix("12:34") && us.time(m).hasSuffix("PM"))
    let de = DetailsText(StringCatalog.shared.strings(AppLocale("de")), locale: Locale(identifier: "de_DE"))
    #expect(de.date(m).contains("Juli") && de.time(m) == "12:34")
  }

  /// Given a photo taken in the device's own zone, then its date names no zone ("GMT+00:00" stood after every photo taken at
  /// home); taken in another zone, or in this one at another time of year, the zone is said.
  @Test func theZoneIsSaidOnlyWhereItIsNotTheDevices() {
    let us = DetailsText(StringCatalog.shared.strings(AppLocale("en")), locale: Locale(identifier: "en_US"))
    let utc = TimeZone(identifier: "UTC")!, berlin = TimeZone(identifier: "Europe/Berlin")!
    let atHome = DetailsText.moment(row(0), facts { $0.takenAt = noon; $0.timeZone = "UTC" })
    let said = us.date(atHome, here: utc).replacingOccurrences(of: "\u{202F}", with: " ")
    #expect(said == "Tue, Jul 1, 2025  ·  12:34 PM", "\(said)")
    let summer = DetailsText.moment(row(0), facts { $0.takenAt = noon; $0.timeZone = "Europe/Berlin" })
    #expect(!us.date(summer, here: berlin).contains("GMT"), "Berlin's summer time is Berlin's")
    #expect(us.date(summer, here: utc).hasSuffix("GMT+02:00"))
  }

  /// `camera_utils_test.dart`'s rule.
  @Test func camerasAreNamedOnce() {
    #expect(DetailsText.camera("Canon", "Canon EOS R6m2") == "Canon EOS R6m2")
    #expect(DetailsText.camera("NIKON CORPORATION", "NIKON D850") == "NIKON D850")
    #expect(DetailsText.camera("EASTMAN KODAK COMPANY", "KODAK EASYSHARE C875") == "KODAK EASYSHARE C875")
    #expect(DetailsText.camera("Apple", "iPhone 15 Pro") == "Apple iPhone 15 Pro")
    #expect(DetailsText.camera("LG", "LGE Nexus") == "LG LGE Nexus", "a longer word is another")
    #expect(DetailsText.camera(" ", nil) == nil && DetailsText.camera("X", "") == "X" && DetailsText.camera(nil, "Y") == "Y")
  }

  @Test func exposureLensAndFile() {
    let f = facts { $0.exposureTime = "1/100"; $0.iso = 64; $0.fNumber = 1.78; $0.focalLength = 6.86; $0.fileSize = 2_954_441 }
    #expect(text.exposure(f) == "1/100 s  ·  ISO 64" && text.lens(f) == "ƒ/1.8  ·  6.9 mm")
    #expect(text.exposure(PhotoDetails()) == "" && text.lens(PhotoDetails()) == "")
    var r = row(0)
    r.width = 4000
    r.height = 3000
    #expect(text.file(r, f) == "4000 × 3000  ·  3 MB" && text.file(r, nil) == "4000 × 3000" && text.file(row(0), nil) == "")
    #expect(text.lens(facts { $0.fNumber = 8; $0.focalLength = 1200 }) == "ƒ/8  ·  1200 mm")
  }

  @Test func places() {
    #expect(DetailsText.place(facts { $0.city = "Corvara"; $0.state = ""; $0.country = "Italy" }) == "Corvara, Italy")
    #expect(DetailsText.place(PhotoDetails()) == nil)
    #expect(text.coordinates(facts { $0.latitude = 46.495971; $0.longitude = -11.8 }) == "46.4960, -11.8000")
    #expect(text.coordinates(facts { $0.latitude = 46 }) == nil)
  }

  @Test func whatVoiceOverSays() {
    #expect(text.label(nil, video: true, motion: false, animated: false, day: "1 July", place: nil) == "Video, 1 July")
    #expect(text.label(nil, video: false, motion: true, animated: false, day: "", place: "Rome") == "Live Photo, Rome")
    #expect(text.label(nil, video: false, motion: false, animated: false, day: "1 July", place: "") == "Photo, 1 July")
  }
}

/// "View in timeline" (`view_in_timeline_action_test.dart`, `view_in_timeline_destination_test.dart`,
/// `scroll_to_asset_notifier_test.dart`).
@MainActor struct ViewInTimelineTests {
  private static let me = RemoteId(high: 1, low: 1), them = RemoteId(high: 1, low: 2)
  private static let space = RemoteId(high: 2, low: 1)

  private struct Library: ViewerLibrary {
    var found: Result<RemoteId?, AppError> = .success(nil)
    func row(_ key: RowKey) async throws -> ViewerRow? { nil }
    func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> { AsyncThrowingStream { $0.finish() } }
    func facts(_ key: RowKey) async throws -> PhotoDetails? { nil }
    func stack(_ id: RemoteId) async throws -> [ViewerRow] { [] }
    func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { try found.get() }
  }

  @MainActor private final class Jump: TimelineJump {
    var steps: [String] = []
    let target: ScrollTarget
    init(_ t: ScrollTarget) { target = t }
    private func add(_ s: String) { steps.append(target.request == nil ? s : s + "*") }
    func closeViewer() async { add("close") }
    func leaveSearch() { add("leave search") }
    func showBothLibraries() { add("both") }
    func openMainTimeline() async { add("main") }
    func openSpace(_ id: RemoteId) async { add("space") }
  }

  private func row(remote: Bool = true, owner: RemoteId? = me) -> ViewerRow {
    var r = ViewerRow(
      ref: AssetRef(row: RowKey(low: 5), remote: remote ? RemoteId(high: 4, low: 4) : nil, device: remote ? nil : DeviceKey("d"))!, createdAt: 0)
    r.owner = remote ? owner : nil
    return r
  }

  /// The steps, a star at those with the request already made, and the request.
  private func show(_ r: ViewerRow, _ l: Library = Library(), user: RemoteId? = me) async -> ([String], ScrollTarget) {
    let target = ScrollTarget(), jump = Jump(target)
    await ViewInTimeline(l, user: user, target: target, jump: jump).show(r)
    return (jump.steps, target)
  }

  @Test func ofOnesOwnPhotoTheMainTimelineAskedLast() async {
    let (steps, target) = await show(row(), Library(found: .success(Self.space)))
    #expect(steps == ["close", "leave search", "both", "main"])
    #expect(target.request?.key == RowKey(low: 5) && target.request?.space == nil)
  }

  @Test func ofAPhotoSeenThroughASpaceThatSpaceAskedFirst() async {
    let (steps, target) = await show(row(owner: Self.them), Library(found: .success(Self.space)))
    #expect(steps == ["close", "leave search", "space*"], "a space keeps the library view")
    #expect(target.request?.space == Self.space)
  }

  @Test func otherwiseTheMainTimeline() async {
    #expect(await show(row(owner: Self.them)).0.last == "main", "a partner's")
    #expect(await show(row(remote: false), Library(found: .success(Self.space))).0.last == "main", "on this device only")
    #expect(await show(row(owner: Self.them), Library(found: .success(Self.space)), user: nil).0.last == "main", "nobody is signed in")
    #expect(await show(row(owner: Self.them), Library(found: .failure(.unreachable))).0.last == "main", "the lookup failed")
  }

  @Test func aRequestWaitsIsAnsweredOnceAndOnlyByItsTimeline() {
    let t = ScrollTarget()
    #expect(t.take(for: nil) == nil)
    var told = 0
    t.onRequest = { told += 1 }
    t.ask(RowKey(low: 1), in: Self.space)
    #expect(t.take(for: nil) == nil && t.request != nil, "the main timeline leaves it alone")
    #expect(t.take(for: RemoteId(high: 9, low: 9)) == nil)
    #expect(t.take(for: Self.space) == RowKey(low: 1) && t.take(for: Self.space) == nil)
    t.ask(RowKey(low: 1))
    let first = t.request
    t.ask(RowKey(low: 1))
    #expect(told == 3 && t.request != first, "asked again is another request")
    t.ask(RowKey(low: 2), in: Self.space)
    #expect(t.request?.key == RowKey(low: 2) && t.take(for: nil) == nil, "a newer one replaces it")
  }
}
