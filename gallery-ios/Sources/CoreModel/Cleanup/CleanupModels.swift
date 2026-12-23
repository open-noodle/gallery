import Foundation

// Cleanup: what it lists, counts and asks with. Ported from `mobile/lib/gallery/cleanup`. Ids are the server's own text,
// as requests carry them back.

public enum CleanupQueue: String, CaseIterable, Codable, Sendable {
  case rewind
  case spaceHogs = "space_hogs"
  case bursts, screenshots, blurry, duplicates

  /// Duplicates are resolved by an endpoint of their own, not committed.
  public var commits: Bool { self != .duplicates }
  /// Paged through with a cursor.
  public var isPaged: Bool { self != .rewind && self != .duplicates }
  public var hasFilters: Bool { self == .blurry || self == .spaceHogs }

  /// The overview's cards, in order.
  public static let quickWins: [CleanupQueue] = [.spaceHogs, .bursts, .screenshots, .duplicates, .blurry]
  /// Those whose card shows their first photo. Grouping bursts is the heaviest query, and duplicates have no list.
  public static let withCover: Set<CleanupQueue> = [.spaceHogs, .screenshots, .blurry]
}

public enum CleanupLimits {
  /// The server takes this many ids in one list.
  public static let maxIds = 1000
  public static let pageSize = 100
  /// More is asked for when this many cards are left undecided.
  public static let prefetchRemaining = 10
  /// Groups in one request that resolves duplicates.
  public static let resolveBatch = 50
  /// Pages read to find what saved marks belong to.
  public static let maxRestorePages = 100
  public static let secondsPerPhoto = 4
  public static let collageSize = 3
  public static let previewSize = 4
}

func chunked<T>(_ items: [T], _ size: Int = CleanupLimits.maxIds) -> [[T]] {
  stride(from: 0, to: items.count, by: size).map { Array(items[$0..<min($0 + size, items.count)]) }
}

public enum CleanupBlurReason: String, CaseIterable, Sendable { case all, blurry, dark, bright }
public enum CleanupStrictness: String, CaseIterable, Sendable { case lenient, balanced, strict }
public enum CleanupAssetType: String, CaseIterable, Sendable { case all, image, video }

public struct CleanupAsset: Hashable, Sendable {
  public let id: String
  public let isVideo: Bool
  public let fileName: String
  /// Wall-clock time as taken, in the server's words.
  public let localDateTime: String
  public let thumbhash: String?
  public let width: Int?
  public let height: Int?
  public let duration: Double?
  public let bytes: Int64
  public let isFavorite: Bool
  public let inAlbum: Bool
  public let city: String?
  /// Decided on an earlier visit.
  public let kept: Bool
  /// Why the blurry queue has it. Nil for a reason this version does not know.
  public let reason: CleanupBlurReason?
  public let sharpness: Double?

  public init(
    id: String, isVideo: Bool = false, fileName: String = "", localDateTime: String = "", thumbhash: String? = nil,
    width: Int? = nil,
    height: Int? = nil, duration: Double? = nil, bytes: Int64 = 0, isFavorite: Bool = false, inAlbum: Bool = false,
    city: String? = nil,
    kept: Bool = false, reason: CleanupBlurReason? = nil, sharpness: Double? = nil
  ) {
    self.id = id
    self.isVideo = isVideo
    self.fileName = fileName
    self.localDateTime = localDateTime
    self.thumbhash = thumbhash
    self.width = width
    self.height = height
    self.duration = duration
    self.bytes = bytes
    self.isFavorite = isFavorite
    self.inAlbum = inAlbum
    self.city = city
    self.kept = kept
    self.reason = reason
    self.sharpness = sharpness
  }
}

/// A queue's filters. One that has some sends all of them, defaults included.
public struct CleanupFilters: Hashable, Sendable {
  public let queue: CleanupQueue
  public var strictness = CleanupStrictness.balanced
  public var reason = CleanupBlurReason.all
  public var hidesFaces = true
  public var type = CleanupAssetType.video
  public var minSize = 104_857_600

  public init(_ queue: CleanupQueue) { self.queue = queue }
}

// MARK: Calendar

/// A date, as month times 100 plus day: what the server keys days by, whatever the year.
public func monthDay(_ day: CalendarDay) -> Int { day.month * 100 + day.day }

public struct CleanupDay: Hashable, Sendable {
  public let monthDay: Int
  public let assetCount: Int
  public let wasReviewed: Bool
  public init(monthDay: Int, assetCount: Int, wasReviewed: Bool) {
    self.monthDay = monthDay
    self.assetCount = assetCount
    self.wasReviewed = wasReviewed
  }

  /// A day without photos has nothing to review, so it never shows as reviewed.
  public var isReviewed: Bool { wasReviewed && assetCount > 0 }
}

public struct CleanupCalendar: Hashable, Sendable {
  public let days: [CleanupDay]
  public let daysReviewed: Int
  /// Counted by the server, in the zone that was asked with.
  public let streak: Int
  public init(days: [CleanupDay], daysReviewed: Int, streak: Int) {
    self.days = days
    self.daysReviewed = daysReviewed
    self.streak = streak
  }

  public func day(_ monthDay: Int) -> CleanupDay? { days.first { $0.monthDay == monthDay } }

  /// The next date that has photos and is not reviewed, around the end of the year if need be.
  public func nextUnreviewed(after from: Int) -> Int? {
    let open = days.filter { $0.monthDay != from && $0.assetCount > 0 && !$0.wasReviewed }.map(\.monthDay).sorted()
    return open.first { $0 > from } ?? open.first
  }

  public func progress(month: Int) -> CleanupMonth {
    let count = CalendarDay.lastDay(year: 2000, month: month).day
    let mine = days.filter { $0.monthDay / 100 == month && (1...count).contains($0.monthDay % 100) }
    return CleanupMonth(
      reviewed: mine.count(where: \.isReviewed), days: count, toGo: mine.count { $0.assetCount > 0 && !$0.isReviewed })
  }

  public var completeMonths: Set<Int> { Set((1...12).filter { progress(month: $0).isComplete }) }
}

/// A month across all years, so February has its 29th.
public struct CleanupMonth: Hashable, Sendable {
  public let reviewed: Int
  public let days: Int
  public let toGo: Int
  public var isComplete: Bool { reviewed > 0 && toGo == 0 }
  public static func shifted(_ month: Int, by delta: Int) -> Int { (((month - 1 + delta) % 12) + 12) % 12 + 1 }
}

/// A finished month glows once. What was complete at the first look had been finished before.
public struct CleanupGlow: Hashable, Sendable {
  private var seen: Set<Int>?
  public init() {}

  public mutating func arrive(_ complete: Set<Int>) -> Set<Int> {
    defer { seen = complete }
    return seen.map { complete.subtracting($0) } ?? []
  }
}

/// Shades by quartile of the days that have photos: by share of the busiest, ordinary days would all look alike.
public struct CleanupShades: Hashable, Sendable {
  let q1: Int
  let q2: Int
  let q3: Int
  let max: Int

  public init(_ counts: [Int]) {
    let sorted = counts.filter { $0 > 0 }.sorted()
    func at(_ p: Double) -> Int {
      sorted.isEmpty ? 0 : sorted[Swift.min(Swift.max(Int((p * Double(sorted.count)).rounded(.up)) - 1, 0), sorted.count - 1)]
    }
    q1 = at(0.25)
    q2 = at(0.5)
    q3 = at(0.75)
    max = sorted.last ?? 0
  }

  /// 0 without photos, then 1 to 4.
  public func level(_ count: Int) -> Int {
    if count <= 0 || max <= 0 { return 0 }
    if count >= max { return 4 }
    return count <= q1 ? 1 : count <= q2 ? 2 : count <= q3 ? 3 : 4
  }
}

// MARK: Overview

public struct CleanupYear: Hashable, Sendable {
  public let year: Int
  public let count: Int
  public init(year: Int, count: Int) {
    self.year = year
    self.count = count
  }
}

/// Whole minutes a date's rewind takes, nil below one.
public func rewindMinutes(photos: Int) -> Int? {
  let minutes = (photos * CleanupLimits.secondsPerPhoto + 30) / 60
  return minutes >= 1 ? minutes : nil
}

/// The year with the most photos, the later of two alike.
public func busiestYear(_ years: [CleanupYear]) -> CleanupYear? { years.max { ($0.count, $0.year) < ($1.count, $1.year) } }

/// The city of most photos; the first to get there.
public func dominantCity(_ assets: [CleanupAsset]) -> String? {
  var counts: [String: Int] = [:]
  var best: String?
  for city in assets.compactMap(\.city) where !city.isEmpty {
    counts[city, default: 0] += 1
    if counts[city, default: 0] > best.map({ counts[$0, default: 0] }) ?? 0 { best = city }
  }
  return best
}

/// The server counts bytes in a number that may be anything.
public func wholeBytes(_ bytes: Double) -> Int64 { bytes.isFinite ? Int64(min(max(bytes.rounded(), 0), 1e15)) : 0 }

/// As the server writes sizes (`bytes_units.dart`), so a quota reads like the disk.
public func formatBytes(_ bytes: Int64) -> String {
  let units = ["B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"]
  var value = Double(bytes), unit = 0
  while value >= 1024, unit < units.count - 1 {
    value /= 1024
    unit += 1
  }
  return String(format: unit == 0 ? "%.0f %@" : "%.1f %@", locale: Locale(identifier: "en_US_POSIX"), value, units[unit])
}

public struct CleanupCount: Hashable, Sendable {
  public let count: Int
  public let bytes: Double
  public let analysedPercent: Double?
  public init(count: Int, bytes: Double, analysedPercent: Double? = nil) {
    self.count = count
    self.bytes = bytes
    self.analysedPercent = analysedPercent
  }

  /// The figure is "so far".
  public var isAnalysing: Bool { analysedPercent.map { $0 < 100 } ?? false }
}

/// One quick win on the overview.
public enum CleanupCardState: Hashable, Sendable {
  case loading
  case loaded(CleanupCount)
  /// The card opens all the same, without a figure.
  case failed
  /// This user may not use that queue.
  case hidden

  /// A refusal hides the card; duplicates, once refused, are not asked about again.
  public init(_ error: any Error) {
    if case AppError.forbidden = error { self = .hidden } else { self = .failed }
  }

  /// "Could still free", once every card has answered; failed and hidden ones free nothing.
  public static func couldFree(_ cards: [CleanupCardState]) -> Int64? {
    var bytes: Int64 = 0
    for card in cards {
      switch card {
      case .loading: return nil
      case let .loaded(count): bytes += wholeBytes(count.bytes)
      case .failed, .hidden: break
      }
    }
    return bytes
  }
}

/// What the today card and the day sheet show of a date.
public struct CleanupDayPhotos: Hashable, Sendable {
  public let collage: [CleanupAsset]
  public let preview: [CleanupAsset]
  public let city: String?
  /// Where a saved rewind left off, as its own top bar says it.
  public let resume: Resume?

  public struct Resume: Hashable, Sendable {
    public let decided: Int
    public let total: Int
    public init(decided: Int, total: Int) {
      self.decided = decided
      self.total = total
    }
  }

  /// The years to load: the busiest, or with saved marks every one, as the rewind loads them.
  public static func yearsToLoad(_ years: [CleanupYear], hasMarks: Bool) -> [CleanupYear] {
    hasMarks ? years : [busiestYear(years)].compactMap { $0 }
  }

  public init(_ years: [CleanupYear], photos: [Int: [CleanupAsset]], marks: CleanupMarks?) {
    let shown = busiestYear(years).flatMap { photos[$0.year] } ?? []
    collage = Array(shown.prefix(CleanupLimits.collageSize))
    preview = Array(shown.prefix(CleanupLimits.previewSize))
    city = dominantCity(shown)
    let all = years.flatMap { photos[$0.year] ?? [] }
    // Marks for photos that are gone do not count, as the rewind leaves them out when it restores.
    let marked = all.count { !$0.kept && marks?[$0.id] != nil }
    resume = marked == 0 ? nil : Resume(decided: all.count(where: \.kept) + marked, total: all.count)
  }
}

// MARK: Support

public enum CleanupServerKind: Sendable {
  /// Nothing has been heard of it yet, so nothing is asked.
  case unknown
  case stock, gallery

  /// The sync types it declared decide, else a version above Immich's own.
  public init(version: (major: Int, minor: Int, patch: Int), declaredSyncTypes: Set<String>?) {
    if let declaredSyncTypes {
      self = declaredSyncTypes.contains("SharedSpacesV1") ? .gallery : .stock
    } else if version == (0, 0, 0) {
      self = .unknown
    } else {
      self = version > (5, 0, 0) ? .gallery : .stock
    }
  }
}

public enum CleanupSupport: Hashable, Sendable {
  case unknown
  /// The calendar is the probe's answer, which the overview shows without asking again.
  case supported(CleanupCalendar)
  case unsupported
  /// Hidden for now, and asked again when Library next opens.
  case unavailable

  /// One request to a Gallery server, none to any other. No such path or no permission is a lasting no.
  public static func probe(_ kind: CleanupServerKind, _ server: any CleanupServer) async -> CleanupSupport {
    switch kind {
    case .unknown: return .unknown
    case .stock: return .unsupported
    case .gallery:
      do {
        return .supported(try await server.calendar())
      } catch AppError.gone, AppError.forbidden, AppError.unsupported {
        return .unsupported
      } catch {
        return .unavailable
      }
    }
  }

  public var asksAgain: Bool { self == .unavailable }
}

// MARK: The server

public struct CleanupPage: Hashable, Sendable {
  public let items: [CleanupAsset]
  public let groups: [CleanupSeries]
  public let next: String?
  public init(items: [CleanupAsset], groups: [CleanupSeries], next: String?) {
    self.items = items
    self.groups = groups
    self.next = next
  }
}

public struct CleanupCommit: Hashable, Sendable {
  public var queue: CleanupQueue
  public var trash: [String] = []
  public var favorite: [String] = []
  public var keep: [String] = []
  public var completeMonthDay: Int?
  public init(_ queue: CleanupQueue) { self.queue = queue }
}

public struct CleanupSkipped: Hashable, Sendable {
  public let id: String
  /// The server's word.
  public let reason: String
  public init(id: String, reason: String) {
    self.id = id
    self.reason = reason
  }
}

public struct CleanupCommitted: Hashable, Sendable {
  public let trashed: [String]
  public let favorited: Int
  public let kept: Int
  public let skipped: [CleanupSkipped]
  public init(trashed: [String], favorited: Int, kept: Int, skipped: [CleanupSkipped]) {
    self.trashed = trashed
    self.favorited = favorited
    self.kept = kept
    self.skipped = skipped
  }
}

public struct CleanupResolve: Hashable, Sendable {
  public let group: String
  public let keep: [String]
  public let trash: [String]
  public init(group: String, keep: [String], trash: [String]) {
    self.group = group
    self.keep = keep
    self.trash = trash
  }
}

/// Throws `AppError`.
public protocol CleanupServer: Sendable {
  /// In the device's zone, read again for each call: a trip moves today with the user.
  func calendar() async throws -> CleanupCalendar
  func years(_ monthDay: Int) async throws -> [CleanupYear]
  func photos(_ monthDay: Int, year: Int) async throws -> [CleanupAsset]
  func page(_ queue: CleanupQueue, after cursor: String?, limit: Int, _ filters: CleanupFilters) async throws -> CleanupPage
  func commit(_ commit: CleanupCommit) async throws -> CleanupCommitted
  /// Which are in a shared space and which are from an external library.
  func lookUp(_ ids: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>)
  func duplicates() async throws -> [CleanupSeries]
  /// The groups that were resolved.
  func resolve(_ groups: [CleanupResolve]) async throws -> Set<String>
  func dismiss(_ group: String) async throws
  /// The first is on top.
  func stack(_ ids: [String]) async throws
  func restore(_ ids: [String]) async throws
}
