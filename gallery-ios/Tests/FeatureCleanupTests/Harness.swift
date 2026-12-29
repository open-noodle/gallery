import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Synchronization
@testable import FeatureCleanup

/// A cleanup server in memory, with every call it was asked written down.
final class Server: CleanupServer, CleanupFigures {
  struct World: Sendable {
    var calendar = CleanupCalendar(days: [], daysReviewed: 0, streak: 0)
    var years: [Int: [CleanupAsset]] = [:]
    var queue: [CleanupAsset] = []
    var groups: [CleanupSeries] = []
    var duplicates: [CleanupSeries] = []
    var inSpaces: Set<String> = []
    var external: Set<String> = []
    var counts: [CleanupQueue: CleanupCount] = [:]
    var refusedCounts: [CleanupQueue: AppError] = [:]
    var trash = CleanupCount(count: 2, bytes: 2048)
    var refuseCommit: AppError?
    var refuseEmpty = false
    var refuseCalendar: AppError?
    var refuseRestore = false
  }

  let state = Mutex((World(), [String]()))
  func change(_ body: (inout World) -> Void) { state.withLock { body(&$0.0) } }
  var calls: [String] { state.withLock { $0.1 } }
  private let commitLog = Mutex([CleanupCommit]())
  var sentCommits: [CleanupCommit] { commitLog.withLock { $0 } }

  private func call<T>(_ name: String, _ body: (World) throws -> T) throws -> T {
    try state.withLock {
      $0.1.append(name)
      return try body($0.0)
    }
  }

  func calendar() async throws -> CleanupCalendar {
    try call("calendar") {
      if let error = $0.refuseCalendar { throw error }
      return $0.calendar
    }
  }

  func years(_ monthDay: Int) async throws -> [CleanupYear] {
    try call("years \(monthDay)") { w in
      w.years.map { CleanupYear(year: $0.key, count: $0.value.count) }.filter { $0.count > 0 }.sorted { $0.year > $1.year }
    }
  }

  func photos(_ monthDay: Int, year: Int) async throws -> [CleanupAsset] { try call("photos \(year)") { $0.years[year] ?? [] } }

  func page(_ queue: CleanupQueue, after cursor: String?, limit: Int, _ filters: CleanupFilters) async throws -> CleanupPage {
    try call("page \(queue.rawValue) \(cursor ?? "-")") { w in
      let start = cursor.flatMap { Int($0) } ?? 0, series = queue == .bursts
      let count = series ? w.groups.count : w.queue.count, end = min(start + limit, count)
      return CleanupPage(
        items: series ? [] : Array(w.queue[min(start, end)..<end]), groups: series ? Array(w.groups[min(start, end)..<end]) : [],
        next: end < count ? "\(end)" : nil)
    }
  }

  func commit(_ commit: CleanupCommit) async throws -> CleanupCommitted {
    try call("commit") { w in
      if let error = w.refuseCommit { throw error }
      commitLog.withLock { $0.append(commit) }
      return CleanupCommitted(trashed: commit.trash, favorited: commit.favorite.count, kept: commit.keep.count, skipped: [])
    }
  }

  func lookUp(_ ids: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>) {
    try call("lookup") { ($0.inSpaces.intersection(ids), $0.external.intersection(ids)) }
  }

  func duplicates() async throws -> [CleanupSeries] { try call("duplicates") { $0.duplicates } }
  func resolve(_ groups: [CleanupResolve]) async throws -> Set<String> { try call("resolve") { _ in Set(groups.map(\.group)) } }
  func dismiss(_ group: String) async throws { try call("dismiss \(group)") { _ in } }
  func stack(_ ids: [String]) async throws { try call("stack \(ids.joined(separator: ","))") { _ in } }

  func restore(_ ids: [String]) async throws {
    try call("restore \(ids.joined(separator: ","))") { if $0.refuseRestore { throw AppError.unreachable } }
  }

  func count(_ queue: CleanupQueue, _ filters: CleanupFilters?) async throws -> CleanupCount {
    try call("count \(queue.rawValue)") { w in
      if let error = w.refusedCounts[queue] { throw error }
      return w.counts[queue] ?? CleanupCount(count: 0, bytes: 0)
    }
  }

  func cover(_ queue: CleanupQueue) async throws -> CleanupAsset? { try call("cover \(queue.rawValue)") { $0.queue.first } }
  func trash() async throws -> CleanupCount { try call("trash") { $0.trash } }

  func emptyTrash() async throws {
    try call("empty trash") { if $0.refuseEmpty { throw AppError.validation(nil) } }
  }

  func details(_ id: String) async -> CleanupPhotoDetails { CleanupPhotoDetails(camera: "X100V", albums: ["Holidays"]) }
}

actor Store: CleanupStore {
  var files: [String: Data] = [:]
  func load(_ key: String) -> Data? { files[key] }
  func save(_ key: String, _ data: Data?) { files[key] = data }
}

/// Pictures that arrive when released, so a test can see what a card shows before.
final class Pictures: Sendable {
  let asked = Mutex([String]())
  let held = Mutex([String: CheckedContinuation<CGImage?, Never>]())

  func load(_ asset: CleanupAsset, _ size: CleanupPictureSize) async -> CGImage? {
    guard size == .preview else { return nil }
    asked.withLock { $0.append(asset.id) }
    return await withCheckedContinuation { waiting in held.withLock { $0[asset.id] = waiting } }
  }

  func release(_ id: String, _ image: CGImage? = nil) { held.withLock { $0.removeValue(forKey: id) }?.resume(returning: image) }
  func releaseAll() { held.withLock { all in defer { all = [:] }; return Array(all.values) }.forEach { $0.resume(returning: nil) } }
}

let english = StringCatalog.shared.strings(.english)
let today = CalendarDay(year: 2026, month: 8, day: 15)

func photo(_ id: String, year: Int = 2022, bytes: Int64 = 1000, kept: Bool = false) -> CleanupAsset {
  CleanupAsset(id: id, fileName: "\(id).jpg", localDateTime: "\(year)-08-15T09:00:00.000Z", bytes: bytes, kept: kept)
}

/// A feature over the fake server, with what it said.
@MainActor final class Harness {
  let server = Server()
  let store = Store()
  let online = Shared(true)
  let trash = Shared(true)
  let prefs = Shared<String?>(nil)
  var said: [(String, Bool)] = []
  var undos: [@MainActor () -> Void] = []
  var changed = 0
  var opened: [String] = []
  /// Set before the feature is first used.
  var video: (@Sendable (CleanupAsset) async -> PlayableVideo?)?
  lazy var feature: CleanupFeature = make()

  private func make() -> CleanupFeature {
    let server = server, online = online, trash = trash, prefs = prefs
    let ports = CleanupPorts(
      server: server, figures: server, store: store, user: { "u1" }, support: { .supported(server.state.withLock { $0.0.calendar }) },
      trashEnabled: { trash.value }, isOnline: { online.value }, online: { AsyncStream { $0.finish() } },
      today: { today }, picture: { _, _ in nil }, video: video, loadPrefs: { prefs.value }, savePrefs: { prefs.value = $0 })
    let feature = CleanupFeature(ports, strings: english)
    feature.hooks.say = { [weak self] text, undo in
      self?.said.append((text, undo != nil))
      if let undo { self?.undos.append(undo) }
    }
    feature.hooks.changed = { [weak self] in self?.changed += 1 }
    feature.hooks.openInLibrary = { [weak self] in self?.opened.append($0.id) }
    return feature
  }

  /// Five photos of 15 August over two years, as Flutter's rewind tests have them.
  func day() {
    server.change {
      $0.years = [2022: [photo("a"), photo("b"), photo("c")], 2020: [photo("d", year: 2020), photo("e", year: 2020)]]
      $0.calendar = CleanupCalendar(
        days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: false), CleanupDay(monthDay: 1011, assetCount: 2, wasReviewed: false)],
        daysReviewed: 3, streak: 1)
    }
  }

  var lastSaid: String? { said.last?.0 }
}

/// Waits until the main actor has run what was started.
@MainActor func settle(_ times: Int = 20) async { for _ in 0..<times { await Task.yield() } }

/// A value the ports read and a test changes.
final class Shared<Value: Sendable>: Sendable {
  private let box: Mutex<Value>
  init(_ value: Value) { box = Mutex(value) }
  var value: Value {
    get { box.withLock { $0 } }
    set { box.withLock { $0 = newValue } }
  }
}
