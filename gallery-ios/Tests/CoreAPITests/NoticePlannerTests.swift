import CoreModel
import Foundation
import Testing
@testable import CoreAPI

/// Which unread rows become which notifications (specs/2026-12-14-mobile-notifications-design.md, "Delivering (phones)").
struct NoticePlannerTests {
  private let berlin = TimeZone(identifier: "Europe/Berlin")!
  /// 2026-12-14 12:00 in Berlin.
  private let noon: Int64 = 1_797_246_000_000
  private let hour: Int64 = 3_600_000
  private let day: Int64 = 86_400_000
  private let family = RemoteId(high: 0, low: 7), holidays = RemoteId(high: 0, low: 8)

  private func photos(_ id: String, _ space: RemoteId, _ actor: String, count: Int, at: Int64, name: String = "Family") -> NoticeRow {
    NoticeRow(
      id: id, kind: .spaceNewAssets, createdAt: at, target: .space(space),
      wording: .newPhotos(actors: [actor], actorCount: 1, count: count, space: name), actorIds: ["user-\(actor)"]
    )
  }

  private func invite(_ id: String, at: Int64, expires: Int64? = nil) -> NoticeRow {
    NoticeRow(id: id, kind: .spaceInvite, createdAt: at, expiresAt: expires, target: .space(holidays), wording: .invite(inviter: "Anna", space: "Holidays"))
  }

  private func memory(_ id: String, at: Int64) -> NoticeRow {
    NoticeRow(id: id, kind: .memory, createdAt: at, target: .memory(RemoteId(high: 0, low: 9)), wording: .memory(type: "on_this_day", yearsAgo: 2, count: 4))
  }

  private func plan(
    _ rows: [NoticeRow], off: Set<NoticeKind> = [], ledger: NoticeLedger? = nil, now: Int64? = nil, times: NoticeTimes = .standard
  ) -> NoticePlan {
    NoticePlanner.plan(rows, off: off, ledger: ledger ?? NoticeLedger(registeredAt: noon - 10 * day), now: now ?? noon, times: times, zone: berlin)
  }

  @Test func onlyRowsSinceThisDeviceRegisteredAndOfTheLastThreeDaysArePosted() {
    let registered = noon - day
    let since = plan([invite("before", at: registered - 1), invite("after", at: registered)], ledger: NoticeLedger(registeredAt: registered))
    #expect(since.post.flatMap(\.rows) == ["after"])
    let rows = [invite("old", at: noon - 3 * day - 1), invite("new", at: noon - 3 * day)]
    #expect(plan(rows, ledger: NoticeLedger(registeredAt: noon - 5 * day)).post.flatMap(\.rows) == ["new"])
    #expect(plan(rows, ledger: NoticeLedger()).post.isEmpty, "nothing before the device registered at all")
  }

  @Test func anExpiredRowAndAKindThatIsOffAreNotPosted() {
    let rows = [invite("expired", at: noon - hour, expires: noon), invite("later", at: noon - hour, expires: noon + 1), memory("memory", at: noon - hour)]
    #expect(plan(rows, off: [.memory]).post.flatMap(\.rows) == ["later"])
  }

  @Test func aSpacesRowsAreOneNotificationThatSaysThemTogether() throws {
    let rows = [
      photos("a", family, "Anna", count: 3, at: noon - 2 * hour), photos("b", family, "Tom", count: 20, at: noon - hour),
      photos("c", holidays, "Anna", count: 1, at: noon - hour, name: "Holidays"),
    ]
    let posted = plan(rows).post
    #expect(posted.count == 2)
    let one = try #require(posted.first { $0.target == .space(family) })
    #expect(one.id == "gallery.notice.space.\(family)" && one.thread == "space.\(family)" && one.kind == .spaceNewAssets)
    #expect(one.rows == ["b", "a"] && one.wording == .newPhotos(actors: ["Tom", "Anna"], actorCount: 2, count: 23, space: "Family"))
    #expect(!one.isUpdate && one.at == nil)
  }

  @Test func aLaterRowOfASpaceUpdatesItsNotificationQuietly() throws {
    let first = plan([photos("a", family, "Anna", count: 3, at: noon - 2 * hour)])
    let again = plan([photos("a", family, "Anna", count: 3, at: noon - 2 * hour)], ledger: first.ledger)
    #expect(again.post.isEmpty && again.withdraw.isEmpty, "what is shown is not shown again")
    let later = plan([photos("a", family, "Anna", count: 3, at: noon - 2 * hour), photos("b", family, "Tom", count: 2, at: noon - hour)], ledger: first.ledger)
    let update = try #require(later.post.first)
    #expect(later.post.count == 1 && update.isUpdate && update.id == first.post[0].id)
    #expect(Set(update.rows) == ["a", "b"] && update.wording == .newPhotos(actors: ["Tom", "Anna"], actorCount: 2, count: 5, space: "Family"))
  }

  @Test func moreThanFiveAtOnceAreOneSummary() throws {
    let five = (1...5).map { invite("i\($0)", at: noon - Int64($0) * hour) }
    #expect(plan(five).post.count == 5)
    let six = five + [memory("m", at: noon - hour)]
    let posted = plan(six)
    let summary = try #require(posted.post.first)
    #expect(posted.post.count == 1 && summary.id == NoticePlanner.summaryId && summary.target == .summary && summary.kind == nil)
    #expect(summary.wording == .summary(count: 6) && Set(summary.rows) == Set(six.map(\.id)))
    #expect(plan(six, ledger: posted.ledger).post.isEmpty, "and none of them alone afterwards")
  }

  @Test func whatWasReadElsewhereOrIsGoneIsWithdrawn() {
    let rows = [invite("i", at: noon - hour), photos("a", family, "Anna", count: 1, at: noon - hour), photos("b", family, "Tom", count: 1, at: noon - hour)]
    let first = plan(rows)
    let later = plan([photos("b", family, "Tom", count: 1, at: noon - hour)], ledger: first.ledger)
    #expect(later.withdraw == ["gallery.notice.row.i"] && later.post.isEmpty)
    #expect(later.ledger.posted["gallery.notice.space.\(family)"] == ["b"], "a space's stays while one of its rows is unread")
    #expect(Set(plan([], ledger: later.ledger).withdraw) == ["gallery.notice.space.\(family)"])
  }

  @Test func rowsReadHereAreReadEvenBeforeTheServerKnows() {
    var ledger = plan([invite("i", at: noon - hour)]).ledger
    ledger.read("gallery.notice.row.i", rows: ["i"])
    let later = plan([invite("i", at: noon - hour), invite("j", at: noon - hour)], ledger: ledger)
    #expect(later.post.flatMap(\.rows) == ["j"] && later.ledger.outbox == ["i"])
  }

  @Test func outsideTheDeliveryHoursANotificationWaitsForThemToOpen() throws {
    let late = noon + 10 * hour  // 22:00
    let held = try #require(plan([invite("i", at: late - hour)], now: late).post.first)
    #expect(held.at == noon + 20 * hour, "08:00 the next day")
    let overnight = NoticeTimes(from: 22 * 60, until: 7 * 60, memoryAt: 9 * 60)
    #expect(plan([invite("i", at: late - hour)], now: late, times: overnight).post.first?.at == nil)
    #expect(plan([invite("i", at: noon - hour)], times: overnight).post.first?.at == noon + 10 * hour)
  }

  @Test func aMemoryComesAtTheMemoryHour() {
    let early = noon - 10 * hour  // 02:00
    #expect(plan([memory("m", at: early - hour)], now: early).post.first?.at == noon - 3 * hour, "09:00")
    #expect(plan([memory("m", at: noon - hour)]).post.first?.at == nil, "now, once the hour has passed")
  }
}
