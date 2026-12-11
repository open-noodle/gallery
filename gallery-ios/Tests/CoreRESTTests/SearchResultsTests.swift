@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// What a bucket's columns and a search page say of each photo (search spec 6.3), and the viewer's rows of those the device has
/// no row of (iOS row 21.8).
struct SearchResultsTests {
  static let one = RemoteId("a7a026e9-9ca1-4960-8197-fb1adc269894")!, two = RemoteId("5ec2c666-2090-4b1d-8ade-27503d58745c")!
  static let owner = RemoteId("fd5da66e-5b01-424b-844a-19c2c6cb252b")!

  /// Given a bucket's columns, then each row is a result: its wall clock is the instant moved by its offset, a missing column
  /// reads as unknown, and a row without an id is left out.
  @Test func aBucketsColumnsAreItsRows() throws {
    var b = DTO.TimeBucketAssetResponseDto(
      createdAt: ["2025-01-05T23:00:00.000Z", "2024-01-01T00:00:00Z", "x"], duration: [nil, 4_000, nil],
      fileCreatedAt: ["2023-09-10T22:30:00", "2024-06-02T10:00:00.000Z", "2024-06-02T10:00:00.000Z"],
      id: ["\(Self.one)", "\(Self.two)", "not an id"], isFavorite: [true, false, false], isImage: [true, false, true],
      isTrashed: [false, false, false], livePhotoVideoId: ["\(Self.two)", nil, nil], localOffsetHours: [2, -5.5, 0],
      ownerId: ["\(Self.owner)", "\(Self.owner)", "\(Self.owner)"], projectionType: [nil, nil, nil], ratio: [1.5, 0.5, 1],
      thumbhash: ["AQIDBAU=", nil, nil], visibility: [.timeline, .archive, .timeline]
    )
    b.stack = [[RemoteId.number(7).description, "3"], nil]
    b.city = ["Lisbon", nil]
    let rows = ServerResult.rows(b)
    #expect(rows.map(\.id) == [Self.one, Self.two])
    let a = rows[0], v = rows[1]
    #expect(a.takenAt == MemoryCalls.time("2023-09-10T22:30:00Z") && a.localTakenAt == a.takenAt + 2 * 3_600_000)
    #expect(a.uploadedAt == MemoryCalls.time("2025-01-05T23:00:00Z") && a.owner == Self.owner && a.isFavorite)
    #expect(a.kind == .image && a.motion == Self.two && a.thumbHash == [1, 2, 3, 4, 5] && a.city == "Lisbon")
    #expect(a.stack == RemoteId.number(7) && a.stackCount == 3 && a.ratio == 1.5)
    #expect(v.kind == .video && v.milliseconds == 4_000 && v.visibility == .archive && v.localTakenAt == v.takenAt - 19_800_000)
    #expect(v.stack == nil && v.city == nil && v.thumbHash == nil)
  }

  /// Given a whole asset of a search page, then it says its name, size and wall clock.
  @Test func aPagesAssetIsAResult() throws {
    let a = DTO.AssetResponseDto(
      checksum: "c", createdAt: "2000-01-01T00:00:00.000Z", fileCreatedAt: "2024-05-01T10:00:00.000Z",
      fileModifiedAt: "2024-05-01T10:00:00.000Z", hasMetadata: true, id: "\(Self.one)", isArchived: false, isEdited: true,
      isFavorite: true, isOffline: false, isTrashed: false, localDateTime: "2024-05-01T12:00:00.000Z",
      originalFileName: "paris-1.png", originalPath: "p", ownerId: "\(Self.owner)", type: .image, updatedAt: "2000-01-01T00:00:00.000Z",
      visibility: .timeline, height: .value(300), width: .value(400)
    )
    let r = try #require(ServerResult(a))
    #expect(r.name == "paris-1.png" && r.width == 400 && r.height == 300 && r.isEdited && r.isFavorite)
    #expect(r.localTakenAt == MemoryCalls.time("2024-05-01T12:00:00Z") && r.takenAt == MemoryCalls.time("2024-05-01T10:00:00Z"))
  }

  /// Given `GET /assets/{id}`, then the viewer's row on the grid's row and its details; another's photo names its owner.
  @Test func theWholeAssetIsTheViewersRow() throws {
    let json = parsedJSON(Data(#"""
      {"id":"\#(Self.one)","ownerId":"\#(Self.owner)","type":"VIDEO","originalFileName":"kyoto.mov","fileCreatedAt":"2024-06-03T10:00:00.000Z",
      "localDateTime":"2024-06-03T19:00:00.000Z","duration":"0:00:04.500000","width":1920,"height":1080,"isFavorite":true,
      "isTrashed":false,"visibility":"archive","thumbhash":"AQIDBAU=","stack":{"id":"\#(RemoteId.number(3))","assetCount":2},
      "owner":{"name":"Anna"},"exifInfo":{"city":"Kyoto","make":"Sony","rating":0,"iso":200,"description":"temple"}}
      """#.utf8)) as? [String: Any] ?? [:]
    let key = RowKey(server: Self.one)
    let (row, details) = try #require(ServerAssetCalls.asset(json, on: key, viewer: RemoteId.number(1)))
    #expect(row.ref.row == key && row.ref.remote == Self.one && row.ref.device == nil)
    #expect(row.name == "kyoto.mov" && row.isVideo && row.durationMs == 4_500 && row.width == 1920 && row.visibility == .archive)
    #expect(row.stack == RemoteId.number(3) && row.thumbHash == Data([1, 2, 3, 4, 5]) && row.isFavorite)
    #expect(details.city == "Kyoto" && details.make == "Sony" && details.rating == nil && details.iso == 200 && details.ownerName == "Anna")
    #expect(details.description == "temple")
    #expect(ServerAssetCalls.asset(json, on: key, viewer: Self.owner)?.details.ownerName == nil)
  }

  /// Given a result the device has no row of, then the viewer's row comes at once from the answer, and the whole asset is
  /// fetched once, when the viewer follows it. Every other row is the database's.
  @Test func theViewerCompletesWhatOnlyTheAnswerNamed() async throws {
    let rows = ServerRows(), fetched = Mutex(0)
    var r = ServerResult(id: Self.one, takenAt: 5)
    r.ratio = 1
    rows.keep([r])
    let library = ServerRowsLibrary(Local(), rows: rows) { id, key in
      fetched.withLock { $0 += 1 }
      var row = ViewerRow(ref: AssetRef(row: key, remote: id)!, createdAt: 5)
      row.name = "whole.jpg"
      var details = PhotoDetails()
      details.city = "Kyoto"
      return (row, details)
    }
    let key = RowKey(server: Self.one)
    let resting = try await library.row(key)
    #expect(resting?.name == "" && fetched.withLock { $0 } == 0, "what the grid reads while it rests asks nobody")
    var seen: [String] = []
    for try await row in library.rows(key) { seen.append(row?.name ?? "nil") }
    #expect(seen == ["", "whole.jpg"] && fetched.withLock { $0 } == 1)
    let facts = try await library.facts(key), after = try await library.row(key)
    #expect(facts?.city == "Kyoto" && after?.name == "whole.jpg")
    seen = []
    for try await row in library.rows(key) { seen.append(row?.name ?? "nil") }
    #expect(seen == ["whole.jpg"] && fetched.withLock { $0 } == 1)
    let local = try await library.row(RowKey(low: 3))
    #expect(local?.name == "local")
  }

  /// Given a fetch that fails, then what the answer said stays and the failure is said.
  @Test func aFailedFetchKeepsTheAnswersRow() async throws {
    let rows = ServerRows()
    rows.keep([ServerResult(id: Self.one, takenAt: 5)])
    let library = ServerRowsLibrary(Local(), rows: rows) { _, _ in throw AppError.unreachable }
    var seen: [ViewerRow?] = []
    await #expect(throws: AppError.self) { for try await row in library.rows(RowKey(server: Self.one)) { seen.append(row) } }
    #expect(seen.count == 1 && seen[0]?.ref.remote == Self.one)
  }
}

private struct Local: ViewerLibrary {
  func row(_ key: RowKey) async throws -> ViewerRow? {
    var row = ViewerRow(ref: AssetRef(row: key, remote: RemoteId.number(99))!, createdAt: 0)
    row.name = "local"
    return row
  }

  func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> { AsyncThrowingStream { $0.finish() } }
  func facts(_ key: RowKey) async throws -> PhotoDetails? { nil }
  func stack(_ id: RemoteId) async throws -> [ViewerRow] { [] }
  func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { nil }
}
