import CoreAPI
import CoreModel
import CoreREST
import Foundation
import GalleryImages
import Synchronization
import UITimeline

/// What search needs of the app.
public struct SearchPorts: Sendable {
  public let results: any SearchResultCalls
  public let options: any SearchOptionCalls
  /// The device's rows of the results.
  public let local: any LocalResultRows
  /// Where results the device has no row of are kept for the grid's pictures and the viewer.
  public let rows: ServerRows
  /// The space badges of results the device has no row of; nil leaves them without (B15).
  public var spaces: ResultSpaces?
  public var zone: @Sendable () -> TimeZone = { .current }
  public var now: @Sendable () -> Date = { Date() }

  public init(results: any SearchResultCalls, options: any SearchOptionCalls, local: any LocalResultRows, rows: ServerRows) {
    self.results = results
    self.options = options
    self.local = local
    self.rows = rows
  }
}

/// The option calls the warm-up makes (`SearchCalls`).
public protocol SearchOptionCalls: Sendable {
  func capabilities() async throws -> SearchServer
  func options(_ p: SearchParams, _ dimensions: Set<SearchDimension>) async throws -> SearchOptionsPart
  func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart
  /// An older server's cities of one country, which its suggestions leave out.
  func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount]
}

/// What is known of a source's answer beyond its photos, for the count and the months beside the grid.
public struct SearchAnswer: Hashable, Sendable {
  /// Exact, or nil while it is not known: pages that are still to come and a server that does not say.
  public var total: Int?
  /// In the order of the results: every month from the start for a timeline plan, those read so far for pages.
  public var months: [SearchMonth] = []
  /// Every result is in the index.
  public var isComplete = false

  public init() {}
}

/// Where the grid is to open an answer: what is around that day is read first.
public struct SearchNear: Hashable, Sendable {
  public let day: Int
  /// At least so many photos, and months, on both sides, so that nothing on screen moves as the rest comes.
  public let photos: Int, months: Int
  public init(day: Int, photos: Int, months: Int = 1) {
    self.day = day
    self.photos = photos
    self.months = max(1, months)
  }

  /// The months to read before any is shown.
  func range(_ all: [SearchMonth]) -> Range<Int> {
    let day = CalendarDay(number: day), wanted = day.year * 12 + day.month
    guard let at = all.indices.min(by: { abs(all[$0].year * 12 + all[$0].month - wanted) < abs(all[$1].year * 12 + all[$1].month - wanted) })
    else { return 0..<0 }
    // The closest photo may be in the month before or after.
    var low = max(0, at - 1), high = min(all.count, at + 2), above = 0, below = 0
    while low > 0, above < photos || at - low < months {
      low -= 1
      above += all[low].count
    }
    while high < all.count, below < photos || high - at <= months {
      below += all[high].count
      high += 1
    }
    return low..<high
  }
}

/// The results of one plan as a timeline: a page's grid shows them in place of its own photos. Each result is
/// the device's own row where it has one, and otherwise a row only the answer names (`RowKey(server:)`), kept in `ServerRows`
/// so that its picture loads by its id and the viewer can open it.
///
/// - A timeline plan reads its month buckets, then every month in order, a few at a time.
/// - A smart or metadata plan reads pages as the grid nears their end (`reach`). Metadata pages have no months: their rows
///   are put in the order of their days, newest or oldest first, which the grid groups into days, months and years. Relevance
///   keeps the server's order.
public final class SearchTimeline: TimelineSource {
  public let scope: TimelineScope
  public let plan: SearchPlan
  private let ports: SearchPorts
  private let near: SearchNear?
  private let isFar = Mutex(false)
  private let asked = LiveValue(0)
  /// The furthest position the grid reached.
  private let reached = LiveValue(0)
  private let version = Mutex<Int64>(0)
  /// Rows the grid showed last. Reading again shows nothing shorter until it is through, so a refresh never empties the grid.
  private let shown = Mutex(0)
  /// The answer beyond the photos, as it comes.
  public let answer = LiveValue(SearchAnswer())

  /// Months read at once.
  static let together = 3
  /// Pages read ahead of the furthest position reached.
  static let ahead = 2
  /// Pages read at most to open an answer where the user is.
  static let far = 10
  /// A new snapshot no sooner than this after the last while more is coming: each one is work for the screen.
  static let pace = Duration.milliseconds(120)

  /// `scope` is the page's whose grid it stands in.
  public init(_ plan: SearchPlan, beside scope: TimelineScope, _ ports: SearchPorts, near: SearchNear? = nil) {
    self.plan = plan
    // Relevance has no dates.
    self.near = plan.sort == .relevance ? nil : near
    self.scope = scope
    self.ports = ports
  }

  /// The answer has what is around `near`; else it opens at its top.
  public var opensNear: Bool { near != nil && !isFar.withLock { $0 } }

  public func states() -> AsyncStream<TimelineState> {
    let (states, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
    let task = Task { [self] in
      await read { _ = put.yield($0) }
      put.finish()
    }
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return states
  }

  public func refresh() { asked.update { $0 += 1 } }

  /// The grid shows this position: pages are read until some lie beyond it.
  public func reach(_ position: Int) { reached.update { $0 = max($0, position) } }

  private func read(_ put: @Sendable (TimelineState) -> Void) async {
    put(.loading)
    while !Task.isCancelled {
      let request = asked.value
      do {
        if plan.source == .timeline { try await readMonths(put) } else { try await readPages(put, request) }
      } catch {
        if Task.isCancelled { return }
        put(.failed)
      }
      if asked.value == request { _ = await asked.first { $0 != request } }
    }
  }

  // MARK: Months

  private func readMonths(_ put: @Sendable (TimelineState) -> Void) async throws {
    let months = try await ports.results.months(plan)
    var told = SearchAnswer()
    told.total = months.reduce(0) { $0 + $1.count }
    told.months = months
    answer.set(told)
    var built = Built(plan, ports.zone())
    var last: ContinuousClock.Instant?
    try await withThrowingTaskGroup(of: (Int, [ServerResult]).self) { group in
      // From the month the user is in outwards, the months above it first, or from the first.
      let first = near?.range(months) ?? 0..<0
      let order = Array(first) + (0..<first.lowerBound).reversed() + Array(first.upperBound..<months.count)
      var started = 0, top = first.lowerBound, end = first.lowerBound
      var arrived: [Int: [ServerResult]] = [:]
      func start() {
        guard started < order.count else { return }
        let at = order[started], month = months[at], plan = plan, results = ports.results
        group.addTask { (at, try await results.month(plan, month)) }
        started += 1
      }
      for _ in 0..<Self.together { start() }
      while let (at, results) = try await group.next() {
        // A server call that does not end early when cancelled would otherwise read every month left.
        try Task.checkCancellation()
        arrived[at] = results
        start()
        var grew = false
        while let results = arrived.removeValue(forKey: end) {
          try await add(results, to: &built)
          end += 1
          grew = true
        }
        while end >= first.upperBound, let results = arrived.removeValue(forKey: top - 1) {
          try await add(results, to: &built, above: true)
          top -= 1
          grew = true
        }
        let now = ContinuousClock.now
        if grew, end >= first.upperBound, end - top < months.count, last.map({ now - $0 >= Self.pace }) ?? true, built.count >= self.shown.withLock({ $0 }) {
          last = now
          show(built, put)
        }
      }
    }
    told.isComplete = true
    answer.set(told)
    show(built, put)
  }

  // MARK: Pages

  private func readPages(_ put: @Sendable (TimelineState) -> Void, _ request: Int) async throws {
    var built = Built(plan, ports.zone())
    var page: Int? = 1
    var told = SearchAnswer()
    if plan.asksForTotal { told.total = try await ports.results.total(plan) }
    while let number = page {
      try Task.checkCancellation()
      // Some pages beyond the furthest the grid reached are enough until it reaches further, or the user asks again.
      let enough = reached.value + Self.ahead * SearchCalls.pageSize
      if built.count >= enough, number > 1, !isOnItsWay(built, number) {
        let reach = reached.value
        let changed = await first(
          { [reached] in _ = await reached.first { $0 != reach } }, { [asked] in _ = await asked.first { $0 != request } })
        if Task.isCancelled || changed == 1 { return }
        continue
      }
      let (results, next) = try await ports.results.page(plan, number)
      try await add(results, to: &built)
      page = results.isEmpty ? nil : next
      told.months = built.months
      told.isComplete = page == nil
      if told.isComplete, !plan.asksForTotal { told.total = built.count }
      answer.set(told)
      if let page, isOnItsWay(built, page) { continue }
      if let near { isFar.withLock { $0 = !told.isComplete && !built.isPast(near.day) } }
      if told.isComplete || built.count >= shown.withLock({ $0 }) { show(built, put) }
    }
  }

  /// The pages so far end before the day the answer is to open at.
  private func isOnItsWay(_ built: Built, _ next: Int) -> Bool {
    guard let near else { return false }
    return next <= Self.far && !built.isPast(near.day)
  }

  private func show(_ built: Built, _ put: @Sendable (TimelineState) -> Void) {
    shown.withLock { $0 = built.count }
    put(.ready(built.snapshot(next())))
  }

  // MARK: All of them

  /// Every result's id, in the results' order, read anew from the server whatever the grid reached: "Add all N to an album…"
  ///. Each photo once.
  public func all() async throws -> [RemoteId] {
    var out: [RemoteId] = [], seen = Set<RemoteId>()
    func take(_ results: [ServerResult]) { for r in results where seen.insert(r.id).inserted { out.append(r.id) } }
    if plan.source == .timeline {
      for month in try await ports.results.months(plan) { take(try await ports.results.month(plan, month)) }
      return out
    }
    var page: Int? = 1
    while let number = page {
      let (results, next) = try await ports.results.page(plan, number)
      take(results)
      page = results.isEmpty ? nil : next
    }
    return out
  }

  // MARK: Rows

  /// The device's rows first; the others are kept for the grid's pictures and the viewer before any snapshot names them, with
  /// the spaces they are in, which the answer does not say: one call for the page (B15).
  private func add(_ results: [ServerResult], to built: inout Built, above: Bool = false) async throws {
    let local = try await ports.local.tiles(of: results.map(\.id))
    let away = results.filter { local[$0.id] == nil }
    ports.rows.keep(away)
    let spaces = await ports.spaces?.flags(of: away.map(\.id)) ?? [:]
    built.add(results, local, spaces: spaces, above: above)
  }

  private func next() -> Int64 { version.withLock { $0 += 1; return $0 } }

  /// The index of the one of `ways` that returned first, when the caller is not cancelled first.
  private func first(_ ways: (@Sendable () async -> Void)...) async -> Int? {
    await withTaskGroup(of: Int.self) { group in
      for (at, way) in ways.enumerated() { group.addTask { await way(); return at } }
      let first = await group.next()
      group.cancelAll()
      return first
    }
  }
}

/// The rows so far, as arrays for a snapshot.
struct Built {
  private let plan: SearchPlan
  private let zone: TimeZone
  private var rows: [Row] = []
  private var seen = Set<RowKey>()

  struct Row {
    let key: RowKey
    let day: Int32
    let color: UInt32
    let flags: UInt32
    let shape: UInt16
  }

  init(_ plan: SearchPlan, _ zone: TimeZone) {
    self.plan = plan
    self.zone = zone
  }

  var count: Int { rows.count }

  /// The rows go beyond `day`, in their order.
  func isPast(_ day: Int) -> Bool { rows.last.map { plan.sort == .oldest ? Int($0.day) > day : Int($0.day) < day } ?? false }

  /// A photo already shown is not shown again, such as one a later page names again after the library changed.
  /// `spaces`: the space badges of server rows; the device's rows have their own. `above`: before the rows so far.
  mutating func add(_ results: [ServerResult], _ local: [RemoteId: LocalTile], spaces: [RemoteId: TileFlags] = [:], above: Bool = false) {
    var more: [Row] = []
    for result in results {
      let here = local[result.id], key = here?.key ?? result.row
      guard seen.insert(key).inserted else { continue }
      let hash = result.thumbHash
      more.append(Row(
        key: key, day: day(result), color: here?.color ?? hash.map { $0.count >= 5 ? 0xFF00_0000 | ThumbHash.average($0) : 0 } ?? 0,
        flags: (here?.flags ?? result.tile.union(spaces[result.id] ?? [])).rawValue, shape: here.map { $0.shape != 0 ? $0.shape : result.shape } ?? result.shape
      ))
    }
    if above { rows.insert(contentsOf: more, at: 0) } else { rows += more }
    // Pages say no months: their rows go in the order of their days. The sort keeps the server's order within a day.
    if plan.source != .timeline, plan.sort != .relevance {
      let newest = plan.sort != .oldest
      rows = rows.enumerated().sorted {
        $0.element.day != $1.element.day ? ($0.element.day > $1.element.day) == newest : $0.offset < $1.offset
      }.map(\.element)
    }
  }

  /// Under the day it was taken where it was taken, as the timeline shows it; recently added under the day it came.
  private func day(_ r: ServerResult) -> Int32 {
    if plan.isByUploadDate, let at = r.uploadedAt { return Int32(CalendarDay(Self.date(at), in: zone).number) }
    if let wall = r.localTakenAt { return Int32((wall - (wall % Self.dayMs + Self.dayMs) % Self.dayMs) / Self.dayMs) }
    return Int32(CalendarDay(Self.date(r.takenAt), in: zone).number)
  }

  private static let dayMs: Int64 = 86_400_000
  private static func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

  /// The months of the rows so far, in their order.
  var months: [SearchMonth] {
    var out: [SearchMonth] = []
    for row in rows {
      let day = CalendarDay(number: Int(row.day))
      if let last = out.last, last.year == day.year, last.month == day.month {
        out[out.count - 1] = SearchMonth(year: day.year, month: day.month, count: last.count + 1)
      } else {
        out.append(SearchMonth(year: day.year, month: day.month, count: 1))
      }
    }
    return out
  }

  func snapshot(_ version: Int64) -> IndexSnapshot {
    let shapes = rows.contains { $0.shape != 0 } ? rows.map(\.shape) : nil
    let highs = rows.contains { $0.key.high != 0 } ? rows.map(\.key.high) : nil
    return IndexSnapshot(
      version: version, keysHigh: highs, keysLow: rows.map(\.key.low), days: rows.map(\.day), colors: rows.map(\.color),
      flags: rows.map(\.flags), shapes: shapes
    )
  }
}
