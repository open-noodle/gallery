import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

private final class Recorder: HTTPTransport, @unchecked Sendable {
  var requests: [ApiRequest] = []
  let answer: String
  init(_ answer: String = "{}") { self.answer = answer }
  func execute(_ request: ApiRequest) async throws -> Data {
    requests.append(request)
    return Data(answer.utf8)
  }
}

private struct Sample: Codable, Hashable {
  var kept: String
  var album: Field<String> = .absent
  var owner: Field<Int> = .null
  var note: String?
}

struct GeneratedClientTests {
  private func json(_ v: some Encodable) throws -> String { String(decoding: try ApiCaller(Recorder()).encode(v), as: UTF8.self) }
  private func parse<T: Decodable>(_ t: String, as _: T.Type = T.self) throws -> T { try JSONDecoder().decode(T.self, from: Data(t.utf8)) }

  @Test func absentNullAndValueStayApartBothWays() throws {
    let absent: Sample = try parse(#"{"kept":"a"}"#)
    #expect(absent.album == .absent && absent.owner == .absent && absent.note == nil)
    let null: Sample = try parse(#"{"kept":"a","album":null,"owner":null}"#)
    #expect(null.album == .null && null.owner == .null)
    let set: Sample = try parse(#"{"kept":"a","album":"x","owner":7}"#)
    #expect(set.album == .value("x") && set.owner.valueOrNil == 7)

    #expect(try json(Sample(kept: "a")) == #"{"kept":"a","owner":null}"#)
    #expect(try json(Sample(kept: "a", album: .null, owner: .absent)) == #"{"album":null,"kept":"a"}"#)
    #expect(try json(Sample(kept: "a", album: .value("x"), owner: .value(1))) == #"{"album":"x","kept":"a","owner":1}"#)
  }

  @Test func aValueFromANewerServerIsKeptAndSentBack() throws {
    let kind: DTO.AssetTypeEnum = try parse(#""HOLOGRAM""#)
    #expect(!kind.isKnown && kind.rawValue == "HOLOGRAM")
    #expect(try json([kind]) == #"["HOLOGRAM"]"#)
    let image: DTO.AssetTypeEnum = try parse(#""IMAGE""#)
    #expect(image.isKnown)
  }

  @Test func fieldsFromANewerServerAreIgnored() async throws {
    let ping = try await ServerAPI(ApiCaller(Recorder(#"{"res":"pong","brandNew":{"a":[1]}}"#))).pingServer()
    #expect(ping.res == "pong")
  }

  @Test func aCallNamesItsMethodPathAndQuery() async throws {
    let server = Recorder("[]")
    _ = try? await AlbumsAPI(ApiCaller(server)).getAllAlbums(assetId: "a/b", isShared: true)
    let sent = try #require(server.requests.first)
    #expect(sent.method == "GET" && sent.path == ["albums"] && sent.body == nil)
    let query = sent.query.filter { !$0.1.isEmpty }.map { "\($0.0)=\($0.1.joined(separator: ","))" }.sorted()
    #expect(query == ["assetId=a/b", "isShared=true"])
  }

  @Test func queryValuesAreWireValues() {
    #expect(queryValue(nil as String?) == [])
    #expect(queryValue(DTO.AssetTypeEnum.image) == ["IMAGE"])
    #expect(queryValue(["a", "b"]) == ["a", "b"])
    #expect(queryValue([DTO.AssetTypeEnum.image]) == ["IMAGE"])
    #expect(queryValue(Optional(3)) == ["3"] && queryValue(Optional(false)) == ["false"])
  }

  @Test func anUndecodableAnswerSaysNothingOfWhatItHeld() async throws {
    do {
      _ = try await ServerAPI(ApiCaller(Recorder(#"{"res":{"secret":"hunter2"}}"#))).pingServer()
      Issue.record("should have failed")
    } catch let AppError.bug(cause) {
      #expect(!"\(cause)".contains("hunter2") && "\(cause)".contains("undecodable"))
    }
  }

  @Test func looseJSONSurvives() throws {
    let text = #"{"a":[1,2.5,"x",true,null],"b":{"c":false}}"#
    let value: JSONValue = try parse(text)
    #expect(try json(value) == text)
  }

  @Test func whatIsNotJSONIsListed() {
    for id in ["uploadAsset", "viewAsset", "downloadAsset", "getSyncStream", "playAssetVideo"] { #expect(skippedOperations.contains(id), "\(id)") }
  }
}
