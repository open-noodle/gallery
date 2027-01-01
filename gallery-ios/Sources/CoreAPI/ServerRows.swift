import CoreModel
import Foundation
import Synchronization

// Search results in a page's grid: each result is the device's own row where it has one, and otherwise a
// row only the server's answer names (`RowKey(server:)`), whose picture comes by its id and which the viewer completes.

/// One photo of a server's answer to a search, as the answer said it.
public struct ServerResult: Hashable, Sendable {
  public var id: RemoteId
  public var owner: RemoteId?
  public var kind = PhotoKind.image
  /// Empty from a timeline bucket, which has no names.
  public var name = ""
  /// When it was taken, in milliseconds.
  public var takenAt: Int64
  /// The wall clock where it was taken, as if it were UTC: the day it is shown under. Nil where the answer does not say.
  public var localTakenAt: Int64?
  /// When it was uploaded.
  public var uploadedAt: Int64?
  public var width: Int?
  public var height: Int?
  /// Width over height, as a bucket gives it instead of a size.
  public var ratio: Double?
  public var milliseconds: Int64?
  public var isFavorite = false
  /// A model picked it (AI stars), the same for everybody.
  public var isAiStarred = false
  public var isEdited = false
  public var visibility = ViewerRow.Visibility.timeline
  /// The moving part of a Live Photo.
  public var motion: RemoteId?
  public var stack: RemoteId?
  /// Photos of its stack, itself included; 0 without one.
  public var stackCount = 0
  public var thumbHash: [UInt8]?
  public var city: String?

  public init(id: RemoteId, takenAt: Int64) {
    self.id = id
    self.takenAt = takenAt
  }

  /// Height over width, as `IndexSnapshot.shapes` keeps it; 0 when unknown.
  public var shape: UInt16 {
    if let width, let height, width > 0, height > 0 { return IndexSnapshot.Shape.encode(width: Int64(width), height: Int64(height)) }
    guard let ratio, ratio > 0, ratio.isFinite else { return 0 }
    return IndexSnapshot.Shape.encode(width: Int64((ratio * 10_000).rounded()), height: 10_000)
  }

  /// What a tile draws of it without the database: on the server alone.
  public var tile: TileFlags {
    var flags = TileFlags.onServer
    if kind == .video { flags.insert(.video) }
    if motion != nil { flags.insert(.motion) }
    if isFavorite { flags.insert(.favorite) }
    if isAiStarred { flags.insert(.aiStar) }
    if isEdited { flags.insert(.edited) }
    if stackCount > 1 { flags.insert(.stack) }
    if isAnimated { flags.insert(.gif) }
    return flags
  }

  /// An image that moves by itself.
  public var isAnimated: Bool { kind == .image && motion == nil && (milliseconds ?? 0) > 0 }

  /// The row it stands for in a grid of results.
  public var row: RowKey { RowKey(server: id) }

  public var facts: PhotoFacts? {
    guard let ref = AssetRef(row: row, remote: id) else { return nil }
    let size = sizeOrRatio
    return PhotoFacts(
      ref: ref, owner: owner, kind: kind, name: name, createdAt: takenAt, width: size?.width, height: size?.height,
      milliseconds: milliseconds, isEdited: isEdited, isAnimated: isAnimated, thumbHash: thumbHash, stack: stackCount, city: city
    )
  }

  /// What the viewer can show before it has the whole asset: no name, no file, no details.
  public var viewerRow: ViewerRow? {
    guard let ref = AssetRef(row: row, remote: id) else { return nil }
    var row = ViewerRow(ref: ref, createdAt: takenAt)
    row.isVideo = kind == .video
    row.isAnimated = isAnimated
    row.motion = motion
    let size = sizeOrRatio
    row.width = size?.width
    row.height = size?.height
    row.durationMs = milliseconds
    row.name = name
    row.owner = owner
    row.isFavorite = isFavorite
    row.isAiStarred = isAiStarred
    row.isEdited = isEdited
    row.visibility = visibility
    row.stack = stack
    row.thumbHash = thumbHash.map { Data($0) }
    row.localDateTime = localTakenAt
    return row
  }

  /// A bucket says only the ratio: a size of that shape stands in for it.
  private var sizeOrRatio: (width: Int, height: Int)? {
    if let width, let height, width > 0, height > 0 { return (width, height) }
    guard let ratio, ratio > 0, ratio.isFinite else { return nil }
    return (Int((ratio * 1000).rounded()), 1000)
  }
}

/// A result's row as the device has it, with its tile.
public struct LocalTile: Hashable, Sendable {
  public let key: RowKey
  /// Opaque ARGB, or 0.
  public let color: UInt32
  public let flags: TileFlags
  public let shape: UInt16

  public init(key: RowKey, color: UInt32, flags: TileFlags, shape: UInt16) {
    self.key = key
    self.color = color
    self.flags = flags
    self.shape = shape
  }
}

/// The device's rows of server photos.
public protocol LocalResultRows: Sendable {
  /// Of those of `assets` that are here and may be shown. Never a locked or deleted photo.
  func tiles(of assets: [RemoteId]) async throws -> [RemoteId: LocalTile]
}

/// Which of the viewer's spaces show some of the server's photos (`POST /assets/spaces`): what the web's space badges ask.
public protocol AssetSpaceCalls: Sendable {
  /// Of `assets`, those one of the viewer's spaces shows, with those spaces. One left out is in none.
  func spaces(of assets: [RemoteId]) async throws -> [RemoteId: [RemoteId]]
}

/// The space badges of results the device has no row of (B15): the search answers do not say which spaces a photo is in, so
/// they are asked as the web's badges are, once per page of results, and kept. A photo the server could not answer for (an
/// older server without the call, a failure) shows no badge, and is asked again next time. For one account: cleared when
/// another signs in. Any thread.
public final class ResultSpaces: Sendable {
  private let calls: any AssetSpaceCalls
  /// The colours of the viewer's spaces the device knows; one it does not know yet is counted without its colour.
  private let colors: @Sendable () async -> [RemoteId: SpaceColor]
  /// The user wants space badges (Settings): otherwise nothing is asked.
  private let isWanted: @Sendable () -> Bool
  private let known = Mutex<[RemoteId: [RemoteId]]>([:])
  /// A few large answers' worth; past it, everything is asked again.
  static let most = 60_000

  public init(
    _ calls: any AssetSpaceCalls, colors: @escaping @Sendable () async -> [RemoteId: SpaceColor],
    isWanted: @escaping @Sendable () -> Bool = { true }
  ) {
    self.calls = calls
    self.colors = colors
    self.isWanted = isWanted
  }

  /// The badge of each of `assets` in at least one of the viewer's spaces: those known, and the others in one call.
  public func flags(of assets: [RemoteId]) async -> [RemoteId: TileFlags] {
    guard !assets.isEmpty, isWanted() else { return [:] }
    var found = known.withLock { known in assets.reduce(into: [RemoteId: [RemoteId]]()) { $0[$1] = known[$1] } }
    let asked = assets.filter { found[$0] == nil }
    if !asked.isEmpty, let answer = try? await calls.spaces(of: asked) {
      let answered = Dictionary(uniqueKeysWithValues: asked.map { ($0, answer[$0] ?? []) })
      found.merge(answered) { _, new in new }
      known.withLock { known in
        if known.count + answered.count > Self.most { known.removeAll() }
        known.merge(answered) { _, new in new }
      }
    }
    let inSome = found.filter { !$0.value.isEmpty }
    guard !inSome.isEmpty else { return [:] }
    let colors = await colors()
    return inSome.mapValues { spaces in TileFlags(spaces: spaces.count, color: spaces.count == 1 ? colors[spaces[0]] : nil) }
  }

  public func clear() { known.withLock { $0 = [:] } }
}

/// The results of one plan, in the server's order.
public protocol SearchResultCalls: Sendable {
  /// The months of a timeline plan, in its order.
  func months(_ plan: SearchPlan) async throws -> [SearchMonth]
  func month(_ plan: SearchPlan, _ month: SearchMonth) async throws -> [ServerResult]
  /// A page of a smart or metadata plan, from 1. `next` is nil after the last.
  func page(_ plan: SearchPlan, _ number: Int) async throws -> (results: [ServerResult], next: Int?)
  /// A metadata plan's exact total, for a server without options (`SearchPlan.asksForTotal`).
  func total(_ plan: SearchPlan) async throws -> Int
}

/// What the results named of photos the device has no row of, for the grid's pictures and the viewer, by their rows. For one
/// account: cleared when another signs in. Any thread.
public final class ServerRows: Sendable {
  private struct State {
    var results: [RowKey: ServerResult] = [:]
    /// Oldest first.
    var order: [RowKey] = []
  }

  /// A few large answers' worth; the oldest go first.
  static let most = 60_000
  private let state = Mutex(State())
  private let most: Int

  public init() { most = Self.most }

  init(most: Int) { self.most = most }

  /// Kept, or replaced by what came later.
  public func keep(_ results: [ServerResult]) {
    state.withLock { state in
      for result in results where state.results.updateValue(result, forKey: result.row) == nil { state.order.append(result.row) }
      if state.order.count > most {
        let gone = state.order.count - most
        for key in state.order.prefix(gone) { state.results[key] = nil }
        state.order.removeFirst(gone)
      }
    }
  }

  public func result(_ key: RowKey) -> ServerResult? {
    guard key.isServerOnly else { return nil }
    return state.withLock { $0.results[key] }
  }

  /// Of those of `rows` that are server rows and known.
  public func facts(_ rows: [RowKey]) -> [RowKey: PhotoFacts] {
    state.withLock { state in
      var found: [RowKey: PhotoFacts] = [:]
      for key in rows where key.isServerOnly { if let facts = state.results[key]?.facts { found[key] = facts } }
      return found
    }
  }

  /// What a grid's catalog reads where results may show: `here` for the device's rows, these for server rows.
  public func facts(
    _ rows: [RowKey], here: @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts]
  ) async throws -> [RowKey: PhotoFacts] {
    let local = rows.filter { !$0.isServerOnly }
    var found = local.isEmpty ? [:] : try await here(local)
    found.merge(facts(rows)) { mine, _ in mine }
    return found
  }

  public func clear() { state.withLock { $0 = State() } }
}

/// A selection's photos where search results may be among them: the device's rows from `local`, server rows
/// from the answer that named them, so that an action never skips them.
public struct ServerRowsSelection: SelectionLibrary {
  private let local: any SelectionLibrary
  private let rows: ServerRows

  public init(_ local: any SelectionLibrary, rows: ServerRows) {
    self.local = local
    self.rows = rows
  }

  public func rows(of keys: [RowKey]) async throws -> [ViewerRow] {
    let here = keys.filter { !$0.isServerOnly }
    let found = here.isEmpty ? [] : try await local.rows(of: here)
    return found + keys.filter(\.isServerOnly).compactMap { rows.result($0)?.viewerRow }
  }

  public func rowChanges() -> AsyncThrowingStream<Void, any Error> { local.rowChanges() }
}

/// The timelines, with the facts of server rows from the answer that named them: what checks photos before they go into a
/// space reads their owner there.
public struct ServerRowTimelines: TimelinePort {
  private let local: any TimelinePort
  private let rows: ServerRows

  public init(_ local: any TimelinePort, rows: ServerRows) {
    self.local = local
    self.rows = rows
  }

  public func open(_ scope: TimelineScope) -> any TimelineSource { local.open(scope) }
  public var hasTimelineSpace: LiveValue<Bool?> { local.hasTimelineSpace }
  public func facts(_ keys: [RowKey]) async throws -> [RowKey: PhotoFacts] {
    try await rows.facts(keys) { try await local.facts($0) }
  }
  public func factChanges() -> AsyncStream<Void> { local.factChanges() }
  public func row(of asset: RemoteId) async throws -> RowKey? { try await local.row(of: asset) }
}
