@testable import CoreAPI
import CoreModel
import Foundation
import Testing

struct ServerRowsTests {
  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0xABC0 + n, low: n) }

  /// Given a result the device has no row of, then its row is its id, which no row of the database can be.
  @Test func aServerRowIsItsId() {
    let key = RowKey(server: Self.id(1))
    #expect(key.isServerOnly && !RowKey(low: 7).isServerOnly)
    #expect(key == RowKey(server: Self.id(1)) && key != RowKey(server: Self.id(2)))
  }

  /// Given results kept for the grid, then their facts load pictures by their ids, and no database row is answered.
  @Test func factsAreThoseOfTheAnswer() throws {
    let rows = ServerRows()
    var video = ServerResult(id: Self.id(1), takenAt: 1_000)
    video.kind = .video
    video.milliseconds = 4_000
    video.ratio = 2
    video.thumbHash = [1, 2, 3, 4, 5]
    video.owner = Self.id(9)
    rows.keep([video])
    let facts = try #require(rows.facts([video.row, RowKey(low: video.row.low)])[video.row])
    #expect(facts.ref.remote == Self.id(1) && facts.ref.device == nil && facts.ref.row == video.row)
    #expect(facts.kind == .video && facts.width == 2000 && facts.height == 1000 && facts.thumbHash == [1, 2, 3, 4, 5])
    #expect(rows.facts([RowKey(low: video.row.low)]).isEmpty && rows.result(RowKey(low: 1)) == nil)
    #expect(video.tile == [.onServer, .video] && video.shape == IndexSnapshot.Shape.encode(width: 2, height: 1))
    let row = try #require(rows.result(video.row)?.viewerRow)
    #expect(row.isVideo && row.owner == Self.id(9) && row.ref.remote == Self.id(1) && row.durationMs == 4_000)
  }

  /// Given more results than are kept, then the oldest go; given another account, nothing is left.
  @Test func theOldestGoAndAnotherAccountFindsNone() {
    let rows = ServerRows(most: 3)
    rows.keep((1...5).map { ServerResult(id: Self.id($0), takenAt: 0) })
    #expect(rows.result(RowKey(server: Self.id(1))) == nil && rows.result(RowKey(server: Self.id(2))) == nil)
    #expect(rows.result(RowKey(server: Self.id(5))) != nil)
    rows.clear()
    #expect(rows.result(RowKey(server: Self.id(5))) == nil)
  }

  @Test func marksOfTheAnswer() {
    var r = ServerResult(id: Self.id(1), takenAt: 0)
    r.motion = Self.id(2)
    r.isFavorite = true
    r.stackCount = 3
    #expect(r.tile == [.onServer, .motion, .favorite, .stack])
    var gif = ServerResult(id: Self.id(3), takenAt: 0)
    gif.milliseconds = 900
    #expect(gif.isAnimated && gif.tile == [.onServer, .gif])
  }
}

/// Search results the device has no row of are acted on like any other (search spec 6.10, slice 21i): a selection that has
/// some reads them from the answer, never skipping them, and a space checks their owner from it.
struct ServerRowsActingTests {
  static let me = RemoteId(high: 9, low: 9)

  final class Local: SelectionLibrary, TimelinePort, @unchecked Sendable {
    let row = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: RemoteId(high: 1, low: 1))!, createdAt: 5)
    func rows(of keys: [RowKey]) async throws -> [ViewerRow] { keys.contains(row.ref.row) ? [row] : [] }
    func rowChanges() -> AsyncThrowingStream<Void, any Error> { AsyncThrowingStream { $0.finish() } }
    func open(_ scope: TimelineScope) -> any TimelineSource { fatalError() }
    let hasTimelineSpace = LiveValue<Bool?>(nil)
    func facts(_ rows: [RowKey]) async throws -> [RowKey: PhotoFacts] {
      rows.contains(row.ref.row) ? [row.ref.row: PhotoFacts(ref: row.ref, owner: ServerRowsActingTests.me, kind: .image, name: "", createdAt: 5)] : [:]
    }
    func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
    func row(of asset: RemoteId) async throws -> RowKey? { nil }
  }

  static func result() -> ServerResult {
    var r = ServerResult(id: RemoteId(high: 0xABC, low: 2), takenAt: 7)
    r.owner = me
    return r
  }

  /// Given a selection of a device row and a server row, then both are read, the server row from the answer, with its owner.
  @Test func aSelectionReadsServerRowsFromTheAnswer() async throws {
    let rows = ServerRows(), local = Local(), server = Self.result()
    rows.keep([server])
    let library = ServerRowsSelection(local, rows: rows)
    let read = try await library.rows(of: [local.row.ref.row, server.row, RowKey(server: RemoteId(high: 5, low: 5))])
    #expect(Set(read.map(\.ref.row)) == [local.row.ref.row, server.row])
    #expect(read.first { $0.ref.row == server.row }.map { $0.owner == Self.me && $0.ref.remote == server.id } == true)
  }

  /// Given a server row among photos to be put in a space, then its facts come from the answer, so its owner is known.
  @Test func factsOfServerRowsComeFromTheAnswer() async throws {
    let rows = ServerRows(), local = Local(), server = Self.result()
    rows.keep([server])
    let timelines = ServerRowTimelines(local, rows: rows)
    let facts = try await timelines.facts([local.row.ref.row, server.row])
    #expect(facts.count == 2 && facts[server.row]?.owner == Self.me)
  }
}
