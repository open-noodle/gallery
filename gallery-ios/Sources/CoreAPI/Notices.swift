import CoreModel
import Foundation

// Gallery's notifications (specs/2026-12-14-mobile-notifications-design.md): the server writes rows, this phone posts them in its
// background runs and says when they were read. What is planned here is plain: which rows become which notifications, when, and
// which go away.

/// The kinds the server writes (`notification-kinds.ts`). A row of a kind this version does not know is dropped.
public enum NoticeKind: String, CaseIterable, Codable, Sendable { case spaceNewAssets, spaceInvite, memory, cleanup }

/// Where opening a notification leads.
public enum NoticeTarget: Hashable, Codable, Sendable {
  case space(RemoteId)
  case memory(RemoteId)
  case cleanup
  /// Several things at once: the app opens, nothing in it.
  case summary
}

/// What a notification says, before it is put in words. Nothing of it names a file or shows a picture.
public enum NoticeWording: Hashable, Codable, Sendable {
  /// `actors` newest first, at most three; `actorCount` everybody who added.
  case newPhotos(actors: [String], actorCount: Int, count: Int, space: String)
  case invite(inviter: String, space: String)
  case memory(type: String, yearsAgo: Int?, count: Int)
  case cleanup(count: Int)
  case summary(count: Int)
  /// What the server wrote in English, for a row whose own fields are missing.
  case server(String)
}

/// One unread row of Gallery's (`data.gallery`, version 1) as `GET /notifications` has it.
public struct NoticeRow: Hashable, Sendable {
  public let id: String
  public let kind: NoticeKind
  public let createdAt: Int64
  public let expiresAt: Int64?
  public let target: NoticeTarget
  public let wording: NoticeWording
  /// Everybody who added, for a space's rows put together.
  public let actorIds: [String]

  public init(
    id: String, kind: NoticeKind, createdAt: Int64, expiresAt: Int64? = nil, target: NoticeTarget, wording: NoticeWording,
    actorIds: [String] = []
  ) {
    self.id = id
    self.kind = kind
    self.createdAt = createdAt
    self.expiresAt = expiresAt
    self.target = target
    self.wording = wording
    self.actorIds = actorIds
  }
}

/// When this device lets them in, in minutes of its own day. Kept on the device: it depends on where the phone is.
public struct NoticeTimes: Hashable, Codable, Sendable {
  public var from: Int
  public var until: Int
  /// Memories come at this minute of the day, not when the server wrote them (a weekly memory is written at night in UTC).
  public var memoryAt: Int

  public static let standard = NoticeTimes(from: 8 * 60, until: 21 * 60, memoryAt: 9 * 60)

  public init(from: Int, until: Int, memoryAt: Int) {
    self.from = Self.minute(from)
    self.until = Self.minute(until)
    self.memoryAt = Self.minute(memoryAt)
  }

  private static func minute(_ value: Int) -> Int { min(max(value, 0), 24 * 60 - 1) }

  /// The same from and until: all day. From after until: over midnight.
  public func lets(_ minute: Int) -> Bool {
    if from == until { return true }
    return from < until ? (from..<until).contains(minute) : minute >= from || minute < until
  }

  /// `at` itself while it is let in, otherwise when the window next opens.
  public func next(_ at: Int64, _ zone: TimeZone) -> Int64 {
    let minute = Self.minuteOfDay(at, zone)
    if lets(minute) { return at }
    return Self.next(minute: from, after: at, zone)
  }

  /// The next time the clock shows `minute`, at or after `at`.
  static func next(minute: Int, after at: Int64, _ zone: TimeZone) -> Int64 {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let date = Date(timeIntervalSince1970: Double(at) / 1000)
    let day = calendar.startOfDay(for: date)
    for offset in 0...2 {
      guard let start = calendar.date(byAdding: .day, value: offset, to: day),
            let then = calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: start) else { continue }
      let millis = Int64((then.timeIntervalSince1970 * 1000).rounded())
      if millis >= at { return millis }
    }
    return at
  }

  static func minuteOfDay(_ at: Int64, _ zone: TimeZone) -> Int {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let parts = calendar.dateComponents([.hour, .minute], from: Date(timeIntervalSince1970: Double(at) / 1000))
    return (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
  }
}

/// A notification to post, or to post again in place of the one with its identifier.
public struct PlannedNotice: Hashable, Sendable {
  public let id: String
  /// The system groups by it: a space's notifications are one thread.
  public let thread: String
  /// Nil for the summary of many.
  public let kind: NoticeKind?
  public let target: NoticeTarget
  public let wording: NoticeWording
  /// Every row behind it: opening or dismissing it reads them all.
  public let rows: [String]
  /// Nil: now. Otherwise epoch milliseconds, held until the window opens or the memory hour.
  public let at: Int64?
  /// It takes the place of one shown before: quietly.
  public let isUpdate: Bool

  public init(
    id: String, thread: String, kind: NoticeKind?, target: NoticeTarget, wording: NoticeWording, rows: [String], at: Int64?, isUpdate: Bool
  ) {
    self.id = id
    self.thread = thread
    self.kind = kind
    self.target = target
    self.wording = wording
    self.rows = rows
    self.at = at
    self.isUpdate = isUpdate
  }
}

/// What this device remembers per account: when it registered, what it posted and what it read without telling the server yet.
/// It goes with the account's caches at sign-out.
public struct NoticeLedger: Hashable, Codable, Sendable {
  public var registeredAt: Int64?
  /// Each notification posted or waiting to be, by its identifier, with the rows behind it.
  public var posted: [String: [String]] = [:]
  /// Rows read here that the server has yet to be told of.
  public var outbox: [String] = []

  public init(registeredAt: Int64? = nil, posted: [String: [String]] = [:], outbox: [String] = []) {
    self.registeredAt = registeredAt
    self.posted = posted
    self.outbox = outbox
  }

  /// Opened, dismissed or acted on: its rows are read, and it is no longer this device's to withdraw.
  public mutating func read(_ notice: String, rows: [String]) {
    posted[notice] = nil
    for row in rows where !outbox.contains(row) { outbox.append(row) }
  }
}

public struct NoticePlan: Hashable, Sendable {
  public var post: [PlannedNotice] = []
  /// Identifiers whose rows were all read or are gone: delivered or still waiting, they go.
  public var withdraw: [String] = []
  public var ledger: NoticeLedger
}

/// From unread rows to notifications, with no flood: only rows written since this device registered and in the last three days,
/// not expired, of a kind that is on; a space's rows as one notification; more than five new ones as a single summary.
public enum NoticePlanner {
  public static let recent: Int64 = 3 * 86_400_000
  public static let mostAtOnce = 5
  static let prefix = "gallery.notice."
  public static let summaryId = prefix + "summary"

  /// Every identifier this planner makes starts so; sign-out withdraws all of them.
  public static func isOurs(_ identifier: String) -> Bool { identifier.hasPrefix(prefix) }

  public static func plan(
    _ rows: [NoticeRow], off: Set<NoticeKind>, ledger old: NoticeLedger, now: Int64, times: NoticeTimes, zone: TimeZone
  ) -> NoticePlan {
    var ledger = old
    let outbox = Set(old.outbox)
    let unread = rows.filter { !outbox.contains($0.id) }
    let unreadIds = Set(unread.map(\.id))
    var withdraw: [String] = []
    for (notice, behind) in old.posted.sorted(by: { $0.key < $1.key }) {
      let still = behind.filter { unreadIds.contains($0) }
      if still.isEmpty {
        withdraw.append(notice)
        ledger.posted[notice] = nil
      } else {
        ledger.posted[notice] = still
      }
    }
    let shown = Set(ledger.posted.values.joined())
    guard let registeredAt = ledger.registeredAt else { return NoticePlan(withdraw: withdraw, ledger: ledger) }
    let fresh = unread.filter { row in
      !shown.contains(row.id) && row.createdAt >= registeredAt && row.createdAt >= now - recent && (row.expiresAt ?? .max) > now
        && !off.contains(row.kind)
    }.sorted { ($0.createdAt, $0.id) > ($1.createdAt, $1.id) }

    // Newest first: a space's notification says who added last.
    var groups: [(id: String, rows: [NoticeRow])] = []
    for row in fresh {
      let id = identifier(row)
      if let at = groups.firstIndex(where: { $0.id == id }) { groups[at].rows.append(row) } else { groups.append((id, [row])) }
    }
    let byId = Dictionary(unread.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    var post: [PlannedNotice] = []
    let updates = groups.filter { ledger.posted[$0.id] != nil }, new = groups.filter { ledger.posted[$0.id] == nil }
    for group in updates {
      let before = (ledger.posted[group.id] ?? []).compactMap { byId[$0] }
      let all = group.rows + before
      post.append(notice(group.id, all, now: now, times: times, zone: zone, isUpdate: true))
      ledger.posted[group.id] = all.map(\.id)
    }
    if new.count > mostAtOnce {
      let before = ledger.posted[summaryId] ?? []
      let rows = new.flatMap { $0.rows.map(\.id) } + before
      let count = new.count + (before.isEmpty ? 0 : 1)
      post.append(PlannedNotice(
        id: summaryId, thread: "summary", kind: nil, target: .summary, wording: .summary(count: count), rows: rows,
        at: held(times.next(now, zone), now), isUpdate: !before.isEmpty
      ))
      ledger.posted[summaryId] = rows
    } else {
      for group in new {
        post.append(notice(group.id, group.rows, now: now, times: times, zone: zone, isUpdate: false))
        ledger.posted[group.id] = group.rows.map(\.id)
      }
    }
    return NoticePlan(post: post, withdraw: withdraw, ledger: ledger)
  }

  static func identifier(_ row: NoticeRow) -> String {
    if row.kind == .spaceNewAssets, case let .space(space) = row.target { return prefix + "space.\(space)" }
    return prefix + "row.\(row.id)"
  }

  /// `rows` newest first.
  private static func notice(
    _ id: String, _ rows: [NoticeRow], now: Int64, times: NoticeTimes, zone: TimeZone, isUpdate: Bool
  ) -> PlannedNotice {
    let first = rows[0]
    var at = times.next(now, zone)
    if first.kind == .memory {
      let hour = TimeHelp.today(times.memoryAt, now, zone)
      at = times.next(max(hour, now), zone)
    }
    let thread: String = switch first.target {
    case let .space(space): "space.\(space)"
    default: first.kind.rawValue
    }
    return PlannedNotice(
      id: id, thread: thread, kind: first.kind, target: first.target, wording: rows.count == 1 ? first.wording : together(rows),
      rows: rows.map(\.id), at: held(at, now), isUpdate: isUpdate
    )
  }

  private static func held(_ at: Int64, _ now: Int64) -> Int64? { at > now ? at : nil }

  /// A space's rows as one: everybody who added, the names of the last ones, all the photos.
  static func together(_ rows: [NoticeRow]) -> NoticeWording {
    var names: [String] = [], ids = Set<String>(), count = 0, most = 0, space = ""
    for row in rows {
      ids.formUnion(row.actorIds)
      guard case let .newPhotos(actors, actorCount, added, name) = row.wording else { continue }
      for actor in actors where !names.contains(actor) { names.append(actor) }
      count += added
      most = max(most, actorCount)
      if space.isEmpty { space = name }
    }
    return .newPhotos(actors: Array(names.prefix(3)), actorCount: max(ids.count, most, min(names.count, 1)), count: count, space: space)
  }
}

private enum TimeHelp {
  /// Today's `minute`, in `zone`.
  static func today(_ minute: Int, _ now: Int64, _ zone: TimeZone) -> Int64 {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let day = calendar.startOfDay(for: Date(timeIntervalSince1970: Double(now) / 1000))
    let then = calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: day) ?? day
    return Int64((then.timeIntervalSince1970 * 1000).rounded())
  }
}

// MARK: What notices need of the system

/// The system's permission as the server is told it.
public enum NoticePermission: String, Hashable, Sendable {
  case notAsked, provisional, allowed, denied

  /// What may be delivered: provisional ones go quietly to the Notification Center.
  public var delivers: Bool { self == .allowed || self == .provisional }
}

/// The system's notifications.
public protocol NoticeSystem: Sendable {
  func permission() async -> NoticePermission
  /// Quiet delivery without a question (iOS's provisional authorization), until the moment the full question is worth asking.
  func askQuietly() async
  /// A notice whose identifier is there already, shown or waiting, is replaced.
  func post(_ notices: [PlannedNotice]) async
  /// Shown or waiting.
  func withdraw(_ identifiers: [String]) async
  /// Everything `NoticePlanner` made, at sign-out.
  func withdrawAll() async
}

// MARK: What the user does with one

public enum NoticeAction: String, Hashable, Sendable { case open, dismiss, turnOff, muteWeek }

/// A notification as the system hands it back: the rows behind it come with it.
public struct NoticeResponse: Hashable, Sendable {
  public let id: String
  public let kind: NoticeKind?
  public let target: NoticeTarget
  public let rows: [String]
  public let action: NoticeAction

  public init(id: String, kind: NoticeKind?, target: NoticeTarget, rows: [String], action: NoticeAction) {
    self.id = id
    self.kind = kind
    self.target = target
    self.rows = rows
    self.action = action
  }
}

public enum NoticeOpening: Hashable, Sendable {
  case route(Route)
  /// The app, nothing in it.
  case app
  /// What it was about is gone or no longer the user's (403, 404).
  case unavailable
  /// Not opened: dismissed, or an action.
  case none
}

// MARK: The settings

/// One kind as the server keeps it for the account.
public struct NoticePreference: Hashable, Sendable {
  public let kind: String
  public var value: String
  public let allowed: [String]
  public let standard: String

  public init(kind: String, value: String, allowed: [String], standard: String) {
    self.kind = kind
    self.value = value
    self.allowed = allowed
    self.standard = standard
  }

  public var isOn: Bool { value != "off" }
}

/// The viewer's own choice for one space.
public struct SpaceNotice: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public let name: String
  public var isOn: Bool
  /// Epoch milliseconds; muted only while it is ahead.
  public var mutedUntil: Int64?

  public init(id: RemoteId, name: String, isOn: Bool, mutedUntil: Int64?) {
    self.id = id
    self.name = name
    self.isOn = isOn
    self.mutedUntil = mutedUntil
  }

  public func isMuted(at now: Int64) -> Bool { (mutedUntil ?? 0) > now }
}

/// The server's half of the notification settings. Absent where the server has no `galleryNotifications`.
public protocol NoticeSettingsPort: Sendable {
  /// The server has them and somebody is signed in.
  var isAvailable: Bool { get }
  func preferences() async throws -> [NoticePreference]
  /// One kind; the others are left as they are, so an older app never resets a newer kind.
  func set(_ kind: String, _ value: String) async throws -> [NoticePreference]
  func spaces() async throws -> [SpaceNotice]
  func space(_ id: RemoteId) async throws -> SpaceNotice?
  /// On or off, and muted until a time (nil: not muted).
  func setSpace(_ id: RemoteId, isOn: Bool, mutedUntil: Int64?) async throws
  /// The page of `space` is on screen (nil: none is): its notification goes, and none is shown for it while it stays.
  func looking(at space: RemoteId?)
}
