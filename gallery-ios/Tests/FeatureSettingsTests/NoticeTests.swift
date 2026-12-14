@testable import FeatureSettings
import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UserNotifications

private let english = StringCatalog.shared.strings(.english)
private let family = RemoteId(high: 0, low: 7)

private func planned(_ kind: NoticeKind?, _ target: NoticeTarget, _ wording: NoticeWording, rows: [String] = ["r1"]) -> PlannedNotice {
  PlannedNotice(id: "gallery.notice.x", thread: "t", kind: kind, target: target, wording: wording, rows: rows, at: nil, isUpdate: false)
}

/// What a notification says, in the app's language, and what a locked screen shows instead.
struct NoticeWordsTests {
  @Test func aSpacesPhotosSayWhoAddedHowManyAndWhere() {
    let one = NoticeWords.text(planned(.spaceNewAssets, .space(family), .newPhotos(actors: ["Anna"], actorCount: 1, count: 23, space: "Family")), english)
    #expect(one.title == "New photos in a space" && one.body == "Anna added 23 photos to Family")
    let many = NoticeWords.body(.newPhotos(actors: ["Anna", "Tom"], actorCount: 3, count: 40, space: "Family"), english)
    #expect(many == "Anna and 2 others added 40 photos to Family")
    #expect(NoticeWords.body(.newPhotos(actors: ["Anna"], actorCount: 1, count: 1, space: "Family"), english) == "Anna added 1 photo to Family")
  }

  @Test func eachKindHasItsSentence() {
    #expect(NoticeWords.body(.invite(inviter: "Anna", space: "Family"), english) == "Anna invited you to Family")
    #expect(NoticeWords.body(.memory(type: "on_this_day", yearsAgo: 3, count: 12), english) == "3 years ago today: 12 photos")
    #expect(NoticeWords.body(.memory(type: "birthday", yearsAgo: 3, count: 12), english).hasPrefix("A birthday is coming up"), "never today")
    #expect(NoticeWords.body(.memory(type: "on_this_day", yearsAgo: nil, count: 0), english) == "You have new memories to look back on")
    #expect(NoticeWords.body(.cleanup(count: 12), english) == "12 new photos to tidy up")
    #expect(NoticeWords.body(.summary(count: 6), english) == "You have 6 updates")
    #expect(NoticeWords.body(.server("Anna added 2 photos"), english) == "Anna added 2 photos", "the server's English where nothing else is known")
  }

  /// A locked screen names no person and no space: only the kind.
  @Test func aLockedScreenShowsOnlyTheKind() {
    #expect(NoticeWords.hidden(.spaceNewAssets, english) == "New photos in a space")
    #expect(NoticeWords.hidden(.spaceInvite, english) == "You were invited to a space")
    #expect(NoticeWords.hidden(.memory, english) == "New memory")
    #expect(NoticeWords.hidden(.cleanup, english) == "Photos to tidy up")
  }
}

/// What a notification carries comes back whole with the user's answer, also after the app was ended.
struct NoticeCodecTests {
  @Test func theRowsKindAndTargetComeBackWithEachAnswer() throws {
    let notice = planned(.spaceNewAssets, .space(family), .newPhotos(actors: ["A"], actorCount: 1, count: 1, space: "F"), rows: ["a", "b"])
    let info: [AnyHashable: Any] = [NoticeCodec.key: NoticeCodec.info(notice)]
    let open = try #require(NoticeCodec.response(id: "gallery.notice.space.\(family)", info: info, action: UNNotificationDefaultActionIdentifier))
    #expect(open == NoticeResponse(id: "gallery.notice.space.\(family)", kind: .spaceNewAssets, target: .space(family), rows: ["a", "b"], action: .open))
    #expect(NoticeCodec.response(id: "gallery.notice.x", info: info, action: UNNotificationDismissActionIdentifier)?.action == .dismiss)
    #expect(NoticeCodec.response(id: "gallery.notice.x", info: info, action: NoticeCodec.turnOff)?.action == .turnOff)
    #expect(NoticeCodec.response(id: "gallery.notice.x", info: info, action: NoticeCodec.mute)?.action == .muteWeek)
    let summary = planned(nil, .summary, .summary(count: 6))
    #expect(NoticeCodec.response(id: "gallery.notice.summary", info: [NoticeCodec.key: NoticeCodec.info(summary)], action: "x")?.target == .summary)
  }

  @Test func anotherNotificationIsNotOurs() {
    #expect(NoticeCodec.response(id: "backup.stale", info: [:], action: UNNotificationDefaultActionIdentifier) == nil)
    #expect(NoticeCodec.response(id: "gallery.notice.x", info: ["gallery": ["target": "elsewhere"]], action: "") == nil)
  }

  /// While a space's page is on screen, its new photos show no banner; everything else does.
  @Test func nothingShowsForTheSpaceOnScreen() {
    let space = [NoticeCodec.key: NoticeCodec.info(planned(.spaceNewAssets, .space(family), .cleanup(count: 1)))] as [AnyHashable: Any]
    let invite = [NoticeCodec.key: NoticeCodec.info(planned(.spaceInvite, .space(family), .cleanup(count: 1)))] as [AnyHashable: Any]
    #expect(!NoticeCodec.shows(info: space, lookingAt: family))
    #expect(NoticeCodec.shows(info: space, lookingAt: RemoteId(high: 0, low: 8)) && NoticeCodec.shows(info: space, lookingAt: nil))
    #expect(NoticeCodec.shows(info: invite, lookingAt: family))
  }
}

/// The server's half of the settings, as a fake keeps it.
final class FakeNoticeSettings: NoticeSettingsPort, @unchecked Sendable {
  let state = Mutex((
    available: true, kinds: [
      NoticePreference(kind: "spaceNewAssets", value: "on", allowed: ["on", "off"], standard: "on"),
      NoticePreference(kind: "spaceInvite", value: "on", allowed: ["on", "off"], standard: "on"),
      NoticePreference(kind: "memory", value: "weekly", allowed: ["daily", "weekly", "off"], standard: "weekly"),
      NoticePreference(kind: "cleanup", value: "off", allowed: ["on", "off"], standard: "off"),
      NoticePreference(kind: "albumsLater", value: "on", allowed: ["on", "off"], standard: "on"),
    ],
    spaces: [SpaceNotice(id: family, name: "Family", isOn: true, mutedUntil: nil)], writes: [String](), refuses: false
  ))

  var isAvailable: Bool { state.withLock { $0.available } }
  func preferences() async throws -> [NoticePreference] { state.withLock { $0.kinds } }
  func set(_ kind: String, _ value: String) async throws -> [NoticePreference] {
    try state.withLock { state in
      state.writes.append("\(kind)=\(value)")
      if state.refuses { throw AppError.validation(nil) }
      if let at = state.kinds.firstIndex(where: { $0.kind == kind }) { state.kinds[at].value = value }
      return state.kinds
    }
  }
  func spaces() async throws -> [SpaceNotice] { state.withLock { $0.spaces } }
  func space(_ id: RemoteId) async throws -> SpaceNotice? { state.withLock { $0.spaces.first { $0.id == id } } }
  func setSpace(_ id: RemoteId, isOn: Bool, mutedUntil: Int64?) async throws {
    try state.withLock { state in
      state.writes.append("space \(id) \(isOn) \(mutedUntil.map(String.init) ?? "-")")
      if state.refuses { throw AppError.offline }
    }
  }
  func looking(at _: RemoteId?) {}
}

/// The Notifications screen: the server's kinds and spaces where it has them, Backup's two always.
@MainActor struct NotificationScreenModelTests {
  private func model(_ server: FakeNoticeSettings?, permission: NotificationPermission = .allowed) -> NotificationModel {
    NotificationModel(NotificationAccess(status: { permission }, request: { permission }, openSettings: {}, notices: server), now: { 1_000 })
  }

  /// An older Gallery or stock Immich: nothing is asked of it and only Backup's rows show.
  @Test func withoutTheServersNotificationsOnlyBackupShows() async {
    let server = FakeNoticeSettings()
    server.state.withLock { $0.available = false }
    let without = model(server)
    await without.load()
    #expect(without.kinds == nil && without.spaces.isEmpty)
    let none = model(nil)
    await none.load()
    #expect(none.kinds == nil)
  }

  @Test func theKindsThisVersionKnowsAreShownAndOneIsWrittenAlone() async {
    let server = FakeNoticeSettings(), screen = model(server)
    await screen.load()
    #expect(screen.kinds?.count == 4, "a kind of a newer server is left out")
    #expect(screen.value(.memory) == "weekly" && screen.spaces.map(\.name) == ["Family"])
    await screen.set(.memory, "daily")
    await screen.set(.memory, "hourly")
    #expect(screen.value(.memory) == "daily" && server.state.withLock { $0.writes } == ["memory=daily"], "only allowed values are sent")
    server.state.withLock { $0.refuses = true }
    await screen.set(.cleanup, "on")
    #expect(screen.value(.cleanup) == "off", "back when the server refuses")
  }

  @Test func eachSpaceIsOnOffOrMutedForAWeek() async {
    let server = FakeNoticeSettings(), screen = model(server)
    await screen.load()
    await screen.setSpace(family, isOn: false)
    #expect(screen.spaces[0].isOn == false)
    await screen.muteWeek(family)
    #expect(screen.spaces[0].isOn && screen.spaces[0].mutedUntil == 1_000 + 7 * 86_400_000)
    await screen.setSpace(family, isOn: true)
    #expect(screen.spaces[0].mutedUntil == nil)
    #expect(server.state.withLock { $0.writes } == ["space \(family) false -", "space \(family) true \(1_000 + 7 * 86_400_000)", "space \(family) true -"])
  }

  /// Each space once, by its id: loading again replaces the list, and two spaces of the same name are two rows.
  @Test func eachSpaceIsOneRowWhateverItsNameAndHoweverOftenItLoads() async {
    let server = FakeNoticeSettings(), other = RemoteId(high: 0, low: 8)
    server.state.withLock { $0.spaces.append(SpaceNotice(id: other, name: "Family", isOn: false, mutedUntil: nil)) }
    let screen = model(server)
    await screen.load()
    await screen.load()
    await screen.load()
    #expect(screen.spaces.map(\.id) == [family, other] && screen.spaces.map(\.name) == ["Family", "Family"])
    #expect(screen.spaces.map(\.isOn) == [true, false], "each row says its own space")
    server.state.withLock { $0.spaces.removeFirst() }
    await screen.load()
    #expect(screen.spaces.map(\.id) == [other], "a space left elsewhere goes")
  }

  /// "New photos in a space" off: every space's own switch is off limits. Permission denied: every switch is.
  @Test func theMasterSwitchAndTheSystemsAnswerTurnTheOthersOff() async {
    let server = FakeNoticeSettings(), screen = model(server)
    await screen.load()
    #expect(screen.spacesAreOn && !screen.isDenied)
    await screen.set(.spaceNewAssets, "off")
    #expect(!screen.spacesAreOn)
    let denied = model(FakeNoticeSettings(), permission: .denied)
    await denied.load()
    #expect(denied.isDenied)
  }
}
