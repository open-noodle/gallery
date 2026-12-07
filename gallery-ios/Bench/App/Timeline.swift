import CoreAPI
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Observation
import QuartzCore
import Synchronization
import UITimeline

/// What can happen to the list while it is on screen.
enum Move: String, CaseIterable {
  /// `nothing` is the control: the same list again.
  case insertOne, insertMany, merge, deleteAbove, deleteOnScreen, reset, reorder, redate, nothing
}

/// The benchmark's library: an account, the snapshot shown of it, and everything that can be done to that.
@MainActor @Observable final class Timeline {
  let account: Account
  let model: TimelineModel
  @ObservationIgnored let details: FixtureDetails
  @ObservationIgnored let source: FixtureSource
  @ObservationIgnored private(set) var version: Int64 = 1
  @ObservationIgnored private var made = 0

  init(_ options: Options) {
    account = options.big ? .big(200_000) : .normal(6_000)
    details = FixtureDetails(account)
    source = FixtureSource(account)
    let strings = StringCatalog.shared.strings(AppLocale.choose(Locale.preferredLanguages, from: StringCatalog.shared.locales))
    model = TimelineModel(Thumbs(source), details: details, strings: strings)
    model.headings = options.headings
    if let d = options.density { model.restore(.init(place: nil, density: d, mode: .all)) }
    model.update(TimelineIndex(options.empty ? .empty : account.snapshot(personal: options.personal)))
  }

  var index: TimelineIndex { model.index }

  // MARK: what actions do to it

  @ObservationIgnored private var hidden: Set<RowKey> = []
  @ObservationIgnored private var hearts: [RowKey: Bool] = [:]
  @ObservationIgnored private var whole: IndexSnapshot?
  @ObservationIgnored var isTrash = false
  @ObservationIgnored var isArchive = false

  func hide(_ keys: Set<RowKey>, _ on: Bool) {
    if on { hidden.formUnion(keys) } else { hidden.subtract(keys) }
    rebuild()
  }

  func favorite(_ keys: Set<RowKey>, _ on: Bool) {
    for key in keys { hearts[key] = on }
    rebuild()
  }

  private func rebuild() {
    let all = whole ?? index.snapshot
    whole = all
    version += 1
    var high = [Int64](), low = [Int64](), days = [Int32](), colors = [UInt32](), flags = [UInt32]()
    var shapes: [UInt16]? = all.shapes == nil ? nil : []
    for i in 0..<all.count where !hidden.contains(all.key(i)) {
      let key = all.key(i)
      high.append(key.high)
      low.append(key.low)
      days.append(all.days[i])
      colors.append(all.colors[i])
      if let s = all.shapes { shapes?.append(s[i]) }
      let heart = TileFlags.favorite.rawValue
      flags.append(hearts[key].map { $0 ? all.flags[i] | heart : all.flags[i] & ~heart } ?? all.flags[i])
    }
    model.update(TimelineIndex(
      IndexSnapshot(version: version, keysHigh: high, keysLow: low, days: days, colors: colors, flags: flags, shapes: shapes),
      after: index))
  }

  func isFavorite(_ key: RowKey) -> Bool? { hearts[key] }

  /// As if it had been trashed.
  func remove(_ key: RowKey) {
    guard let i = index.find(key) else { return }
    version += 1
    let s = index.snapshot
    func without<T>(_ a: [T]) -> [T] { Array(a[..<i]) + Array(a[(i + 1)...]) }
    model.update(TimelineIndex(IndexSnapshot(
      version: version, keysHigh: s.keysHigh.map(without), keysLow: without(s.keysLow), days: without(s.days), colors: without(s.colors),
      flags: without(s.flags), shapes: s.shapes.map(without)), after: index))
  }

  /// What `move` makes of the list. Positions on screen decide where.
  func after(_ move: Move) -> TimelineIndex {
    version += 1
    let first = made
    if move == .insertOne { made += 1 } else if move == .insertMany { made += 137 }
    return Timeline.make(move, index, at: model.view?.topPosition ?? 0, version: version, made: first, account)
  }

  private nonisolated static func make(_ move: Move, _ index: TimelineIndex, at: Int, version: Int64, made first: Int, _ account: Account)
    -> TimelineIndex
  {
    let s = index.snapshot
    var made = first
    var keys = s.keysLow, high = s.keysHigh ?? [Int64](repeating: 0, count: s.count)
    // Each photo keeps its shape, as the database's next snapshot says it: without, the nearest level drew squares.
    var days = s.days, colors = s.colors, flags = s.flags, shapes = s.shapes
    func remove(_ r: Range<Int>) {
      keys.removeSubrange(r)
      high.removeSubrange(r)
      days.removeSubrange(r)
      colors.removeSubrange(r)
      flags.removeSubrange(r)
      shapes?.removeSubrange(r)
    }
    func insert(_ k: RowKey, _ day: Int32, at i: Int) {
      keys.insert(k.low, at: i)
      high.insert(k.high, at: i)
      days.insert(day, at: i)
      colors.insert(0xFF00_0000 | Fixtures.colors[account.source(k)], at: i)
      flags.insert(TileFlags.onDevice.rawValue, at: i)
      let fx = Fixtures.photos[account.source(k)]
      shapes?.insert(IndexSnapshot.Shape.encode(width: Int64(fx.width), height: Int64(fx.height)), at: i)
    }
    switch move {
    case .nothing: return index
    case .insertOne, .insertMany:
      for _ in 0..<(move == .insertOne ? 1 : 137) {
        made += 1
        insert(Account.fresh(made), max(days.first ?? 0, Int32(Account.today)), at: 0)
      }
    case .merge:
      // Uploaded: the server knows them, the key and the place stay.
      for i in 0..<min(s.count, 60) { flags[i] |= TileFlags.onServer.rawValue }
      for i in at..<min(s.count, at + 60) { flags[i] = flags[i] ^ TileFlags.onServer.rawValue | TileFlags.onDevice.rawValue }
      return TimelineIndex(s.with(version: version, colors: colors, flags: flags), after: index)
    case .deleteAbove:
      let n = min(23, max(0, at - 200))
      remove(0..<n)
    case .deleteOnScreen:
      if s.count > 1 {
        let i = min(s.count - 1, at + 11)
        remove(i..<i + 1)
      }
    case .reset:
      // Every row is made again, so no key is left.
      high = high.map { $0 + 1 }
    case .reorder:
      if at + 13 < s.count {
        for (a, b) in [(at + 5, at + 9), (at + 12, at + 13)] where days[a] == days[b] {
          keys.swapAt(a, b)
          high.swapAt(a, b)
          colors.swapAt(a, b)
          flags.swapAt(a, b)
          shapes?.swapAt(a, b)
        }
      }
    case .redate:
      // A photo on screen gets another date.
      let i = min(s.count - 1, at + 7), k = s.key(i), f = s.flags[i]
      remove(i..<i + 1)
      insert(k, days.last ?? 0, at: keys.count)
      flags[keys.count - 1] = f
    }
    return TimelineIndex(
      IndexSnapshot(version: version, keysHigh: high, keysLow: keys, days: days, colors: colors, flags: flags, shapes: shapes),
      after: index)
  }

  /// As the app will: built off the main thread, adopted on it.
  func apply(_ move: Move) {
    version += 1
    let first = made, at = model.view?.topPosition ?? 0, old = index, account = account, version = version
    if move == .insertOne { made += 1 } else if move == .insertMany { made += 137 }
    Task.detached(priority: .userInitiated) { [weak self] in
      let new = Timeline.make(move, old, at: at, version: version, made: first, account)
      // One at a time: what was made from an older list is not shown over a newer one.
      await MainActor.run { if let self, self.index === old { self.model.update(new) } }
    }
  }

  /// Marks photos on screen as uploading, then as uploaded.
  func upload() {
    guard let v = model.view else { return }
    let keys = (0..<8).map { index.key(min(index.size - 1, v.topPosition + $0)) }
    for k in keys { details.uploads[k] = .running(since: CACurrentMediaTime(), seconds: 1.6) }
    v.refreshTiles()
    DispatchQueue.main.asyncAfter(deadline: .now() + 1.6) { [self] in
      for k in keys { details.uploads[k] = .finished(at: CACurrentMediaTime()) }
      v.refreshTiles()
    }
  }
}

/// Read-only mode (12.5) of a bench run: `-readOnly 1` (the shell's `-readonly YES` too) turns it on, and holding the account's
/// picture turns it on and off, as the app's setting does. Everything the bench wires reads it live, as the app's ports read
/// the setting.
enum BenchReadOnly {
  private static let state = Mutex(UserDefaults.standard.bool(forKey: "readOnly") || UserDefaults.standard.bool(forKey: "readonly"))
  static var isOn: Bool {
    get { state.withLock { $0 } }
    set { state.withLock { $0 = newValue } }
  }
}

/// Launch arguments: -big 1 -personal 1 -headings 1 -density 3 -rtl 1 -theme 2 -reduced 1 -bench label -moves insertOne,merge.
struct Options {
  private static let d = UserDefaults.standard
  var big = d.bool(forKey: "big")
  var personal = d.bool(forKey: "personal")
  var headings = d.bool(forKey: "headings")
  var rtl = d.bool(forKey: "rtl")
  var empty = d.bool(forKey: "empty")
  var theme = d.integer(forKey: "theme")
  var reduced = d.bool(forKey: "reduced")
  var lane = d.bool(forKey: "lane")
  var density: Int? = d.object(forKey: "density") == nil ? nil : d.integer(forKey: "density")
  /// Zooms there once it is up, as the prototype's argument does.
  var zoom: Int? = d.object(forKey: "zoom") == nil ? nil : d.integer(forKey: "zoom")
  var bench: String? = d.string(forKey: "bench")
  var scenes: String? = d.string(forKey: "scenes")
  var moves: [Move] = (d.string(forKey: "moves") ?? "").split(separator: ",").compactMap { Move(rawValue: String($0)) }
  var every = d.object(forKey: "every") == nil ? 0.45 : d.double(forKey: "every")
  // The actions'.
  var latency = d.object(forKey: "latency") == nil ? 0.15 : d.double(forKey: "latency")
  var refuse = d.bool(forKey: "refuse")
  var unreachable = d.bool(forKey: "unreachable")
  var noTrash = d.bool(forKey: "noTrash")
  var prepare = d.double(forKey: "prepare")
  var surface = d.string(forKey: "surface") ?? "photos"
  /// Opens the page of downloads, or the profile picture's, once it is up.
  var page = d.string(forKey: "page") ?? ""
  // The viewer's.
  var offline = d.bool(forKey: "offline")
  /// Read live: the account's picture turns it on and off (`BenchReadOnly`).
  var readOnly: Bool { BenchReadOnly.isOn }
  var kind = d.string(forKey: "kind") ?? ""
  var tapToNavigate = d.bool(forKey: "tapNav")
  var stillVideos = d.bool(forKey: "still")
  /// Opens the photo at this position once it is up; "loose" without its tile.
  var show: Int? = d.object(forKey: "show") == nil ? nil : d.integer(forKey: "show")
  var loose = d.bool(forKey: "loose")
  /// Its motion this many times slower, and its pictures this many seconds late.
  var slow = d.double(forKey: "slow")
  var loads = d.double(forKey: "loads")
  var jump: Int? = d.object(forKey: "jump") == nil ? nil : d.integer(forKey: "jump")
}
