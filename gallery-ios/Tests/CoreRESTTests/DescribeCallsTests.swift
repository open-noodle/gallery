@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

private final class DescribeTransport: HTTPTransport {
  let answer: Result<String, AppError>
  let sent = Shared<[ApiRequest]>([])
  init(_ answer: Result<String, AppError>) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    sent.change { $0.append(request) }
    return Data(try answer.get().utf8)
  }
}

struct DescribeCallsTests {
  private func describe(_ text: String, _ answer: Result<String, AppError>, language: String? = nil, look: String? = nil) async throws -> (Described, [ApiRequest]) {
    let transport = DescribeTransport(answer)
    return (try await DescribeCalls(ApiCaller(transport)).describe(text, language: language, look: look), transport.sent.value)
  }

  @Test func asksWithTheSentenceAndItsLanguage() async throws {
    let (_, sent) = try await describe("  Ben at the beach \n", .success("{}"), language: "de")
    #expect(sent.count == 1 && sent[0].method == "POST" && sent[0].path == ["search", "describe"])
    #expect(String(decoding: try #require(sent[0].body), as: UTF8.self) == #"{"language":"de","size":24,"text":"Ben at the beach"}"#)
    let (_, picked) = try await describe("it snowed all day", .success("{}"), look: "snowed")
    #expect(String(decoding: try #require(picked[0].body), as: UTF8.self) == #"{"look":"snowed","size":24,"text":"it snowed all day"}"#)
    let (_, long) = try await describe(String(repeating: "a", count: 400), .success("{}"))
    #expect(String(decoding: try #require(long[0].body), as: UTF8.self) == #"{"size":24,"text":"\#(String(repeating: "a", count: 300))"}"#)
  }

  @Test func readsWhatWasUnderstoodAndThePhotos() async throws {
    let (found, _) = try await describe("Ben", .success(#"""
      {"title":"Ben","parts":[
        {"kind":"person","text":"Ben","label":"Ben","isUsed":false,"options":["Ben Meyer","Ben Meyer","Ben Roth"]},
        {"kind":"time","text":"last summer","label":"Summer 2025","isUsed":true}],
       "assets":[{"id":"\#(RemoteId.number(1))","type":"IMAGE","width":4000,"height":3000,"thumbhash":"AQID"}]}
      """#))
    #expect(found.title == "Ben")
    #expect(found.parts == [
      Described.Part(kind: .person, text: "Ben", label: "Ben", isUsed: false, options: ["Ben Meyer", "Ben Roth"]),
      Described.Part(kind: .time, text: "last summer", label: "Summer 2025"),
    ])
    #expect(found.photos == [CreatePhoto(id: .number(1), width: 4000, height: 3000, thumbHash: [1, 2, 3])])
  }

  @Test func whatThisVersionCannotReadTakesNothingWithIt() async throws {
    let (found, _) = try await describe("x", .success(#"""
      {"parts":[{"kind":"mood","text":"happy"},7,{"kind":"place","text":"Oslo"}],
       "assets":[{"id":"no id","type":"IMAGE"},{"id":"\#(RemoteId.number(1))","type":"VIDEO"},
         {"id":"\#(RemoteId.number(2))","type":"IMAGE","isTrashed":true},{"id":"\#(RemoteId.number(3))","type":"IMAGE"}]}
      """#))
    #expect(found.title.isEmpty && found.parts == [Described.Part(kind: .place, text: "Oslo", label: "Oslo")])
    #expect(found.photos == [CreatePhoto(id: .number(3))])
  }

  @Test func aServerWithoutItSaysSoAndOtherFailuresStayWhatTheyAre() async {
    await #expect { try await describe("x", .failure(.gone)) } throws: { if case AppError.unsupported = $0 { true } else { false } }
    await #expect { try await describe("x", .failure(.offline)) } throws: { if case AppError.offline = $0 { true } else { false } }
    await #expect { try await describe("x", .success("[]")) } throws: { if case AppError.bug = $0 { true } else { false } }
  }
}
