@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

private final class CreationTransport: HTTPTransport {
  let answer: Result<String, AppError>
  let sent = Shared<[ApiRequest]>([])
  init(_ answer: Result<String, AppError>) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    sent.change { $0.append(request) }
    return Data(try answer.get().utf8)
  }
}

struct CreationCallsTests {
  private static let rule = #"""
    {"id":"\#(RemoteId.number(9))","fixedKey":null,"name":"Garden","when":"words","personId":null,"words":"flowers","make":"collage","look":"candy","often":"month","isEnabled":false}
    """#
  private static let garden = CreationRule(
    id: .number(9), name: "Garden", recipe: .init(when: .words, words: "flowers", make: .collage, look: .candy), often: .month, isOn: false)

  private func calls(_ answer: Result<String, AppError>) -> (CreationCalls, CreationTransport) {
    let transport = CreationTransport(answer)
    return (CreationCalls(ApiCaller(transport)), transport)
  }

  private func body(_ request: ApiRequest) throws -> String { String(decoding: try #require(request.body), as: UTF8.self) }

  private func creation(_ n: UInt64, make: String = "styled", photos: UInt64 = 1, rule: String = "null") -> String {
    let list = (0..<photos).map { #"{"id":"\#(RemoteId.number(100 + $0))","takenAt":"2024-12-31T23:30:00.000Z","thumbhash":"AQID"}"# }
    return #"{"id":"\#(RemoteId.number(n))","rule":\#(rule),"when":"trip","make":"\#(make)","look":"noir","photos":[\#(list.joined(separator: ","))],"place":"Lisbon","createdAt":"2026-12-24T01:00:00.000Z"}"#
  }

  @Test func readsTheSuggestions() async throws {
    let (calls, transport) = calls(.success("[\(creation(1, rule: Self.rule))]"))
    let photo = Creation.Photo(id: .number(100), year: 2024, thumbHash: [1, 2, 3])
    #expect(try await calls.creations() == [
      Creation(id: .number(1), rule: Self.garden, when: .trip, picture: .init(make: .styled, look: .noir, photos: [photo], place: "Lisbon"))
    ])
    #expect(transport.sent.value.map(\.path) == [["creations"]])
  }

  @Test func leavesOutWhatItCouldNotDraw() async throws {
    let unknown = creation(2, make: "comic", photos: 3), few = creation(3, make: "collage", photos: 1), many = creation(4, make: "strip", photos: 7), short = creation(6, make: "film", photos: 2)
    let (calls, _) = calls(.success("[\(unknown),\(few),\(many),\(short),7,\(creation(5, make: "collage", photos: 2))]"))
    #expect(try await calls.creations().map(\.id) == [.number(5)])
  }

  @Test func aFilmHasMorePhotosWithTheirSizesAndVideos() async throws {
    let film = creation(1, make: "film", photos: 20)
      .replacingOccurrences(of: #""thumbhash":"AQID"}"#, with: #""thumbhash":null,"width":400,"height":300,"duration":null}"#)
      .replacingOccurrences(of: #"\#(RemoteId.number(103))","takenAt":"2024-12-31T23:30:00.000Z","thumbhash":null,"width":400,"height":300,"duration":null"#,
        with: #"\#(RemoteId.number(103))","takenAt":"2024-12-31T23:30:00.000Z","thumbhash":null,"width":1920,"height":1080,"duration":12500"#)
      .replacingOccurrences(of: #""look":"noir""#, with: #""look":"none""#)
    let (calls, _) = calls(.success("[\(film)]"))
    let photos = try #require(try await calls.creations().first).picture.photos.map(\.forFilm)
    #expect(photos.count == 20 && photos[0].size == Collage.Size(400, 300) && photos[0].seconds == nil)
    #expect(photos[3].size == Collage.Size(1920, 1080) && photos[3].seconds == 12.5)
  }

  @Test func findsAPhotoByItsChecksum() async throws {
    func answer(_ rest: String) -> Result<String, AppError> { .success(#"{"results":[{"id":"0",\#(rest)}]}"#) }
    let has = #""action":"reject","reason":"duplicate","assetId":"\#(RemoteId.number(5))""#
    let (calls, transport) = calls(answer(has + #","isTrashed":false"#))
    #expect(try await calls.photo(of: Data([1, 2, 3])) == .number(5))
    #expect(transport.sent.value.map(\.path) == [["assets", "bulk-upload-check"]])
    #expect(try body(transport.sent.value[0]) == #"{"assets":[{"checksum":"AQID","id":"0"}]}"#)
    #expect(try await self.calls(answer(has + #","isTrashed":true"#)).0.photo(of: Data()) == nil)
    #expect(try await self.calls(answer(#""action":"accept""#)).0.photo(of: Data()) == nil)
    await #expect(throws: AppError.self) { try await self.calls(.success("[]")).0.photo(of: Data()) }
  }

  @Test func stacksUnderTheOriginalAndKeepsAStackItIsIn() async throws {
    func sent(_ asset: String) async throws -> [String] {
      let (calls, transport) = calls(.success(asset))
      try await calls.stack(.number(1), .number(2))
      let made = transport.sent.value
      #expect(made.map(\.path) == [["assets", RemoteId.number(1).description], ["stacks"]] && made.map(\.method) == ["GET", "POST"])
      let json = try JSONSerialization.jsonObject(with: try #require(made[1].body)) as? [String: [String]]
      return json?["assetIds"] ?? []
    }
    let one = RemoteId.number(1).description, two = RemoteId.number(2).description, top = RemoteId.number(7).description
    #expect(try await sent(#"{"stack":null}"#) == [one, two])
    #expect(try await sent(#"{"stack":{"primaryAssetId":"\#(one)"}}"#) == [one, two])
    #expect(try await sent(#"{"stack":{"primaryAssetId":"\#(top)"}}"#) == [top, one, two])
  }

  @Test func answersASuggestion() async throws {
    let (calls, transport) = calls(.success(""))
    try await calls.saved(.number(1), as: .number(2))
    try await calls.dismiss(.number(1))
    try await calls.saved(.number(1), as: nil)
    #expect(transport.sent.value.allSatisfy { $0.method == "PUT" && $0.path == ["creations", RemoteId.number(1).description] })
    #expect(try transport.sent.value.map(body) == [#"{"assetId":"\#(RemoteId.number(2))","status":"saved"}"#, #"{"status":"dismissed"}"#, #"{"status":"saved"}"#])
  }

  @Test func readsAndWritesRules() async throws {
    let (list, _) = calls(.success("[\(Self.rule),{\"id\":\"\(RemoteId.number(3))\",\"when\":\"eclipse\"}]"))
    #expect(try await list.rules() == [Self.garden])
    let (one, transport) = calls(.success(Self.rule))
    #expect(try await one.add(name: " Garden ", .init(when: .words, person: .number(4), words: " flowers "), .week) == Self.garden)
    _ = try await one.change(CreationRule(id: .number(9), name: "Ben", recipe: .init(when: .person, person: .number(4), words: "old", make: .thenAndNow)))
    _ = try await one.turn(.number(9), on: true)
    try await one.delete(.number(9))
    let sent = transport.sent.value
    #expect(sent.map(\.method) == ["POST", "PUT", "PUT", "DELETE"])
    #expect(sent.map(\.path) == [["creations", "rules"]] + Array(repeating: ["creations", "rules", RemoteId.number(9).description], count: 3))
    #expect(try body(sent[0]) == #"{"look":"none","make":"collage","name":"Garden","often":"week","personId":null,"when":"words","words":"flowers"}"#)
    #expect(
      try body(sent[1])
        == #"{"look":"none","make":"then_and_now","name":"Ben","often":"week","personId":"\#(RemoteId.number(4))","when":"person","words":null}"#)
    #expect(try body(sent[2]) == #"{"isEnabled":true}"#)
  }

  @Test func previewsARule() async throws {
    let (calls, transport) = calls(.success(#"{"photos":[],"place":null}"#))
    #expect(try await calls.preview(.init(when: .pet, look: .film)) == .init(make: .collage, look: .film, photos: []))
    #expect(transport.sent.value.map(\.path) == [["creations", "rules", "preview"]])
  }

  @Test func aServerWithoutThemSaysSo() async {
    let (none, _) = calls(.failure(.gone)), (offline, _) = calls(.failure(.offline))
    #expect(await failure { _ = try await none.creations() } == "unsupported")
    #expect(await failure { _ = try await none.rules() } == "unsupported")
    #expect(await failure { try await none.dismiss(.number(1)) } == "gone")
    #expect(await failure { _ = try await offline.creations() } == "offline")
  }

  /// The case's name: `AppError` can hold any error, so it has no equality of its own.
  private func failure(_ work: () async throws -> Void) async -> String? {
    do {
      try await work()
      return nil
    } catch { return "\(error)" }
  }
}
