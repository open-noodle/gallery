import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What the recorded answers do not decide: each was a deliberate breakage that all 76 let through.
struct CleanupCallsTests {
  private struct Server: HTTPTransport {
    let answers: [String: String]
    func execute(_ request: ApiRequest) async throws -> Data {
      guard let answer = answers[request.path.joined(separator: "/")] else { throw AppError.gone }
      return Data(answer.utf8)
    }
  }

  private func calls(_ answers: [String: String]) -> CleanupCalls { CleanupCalls(ApiCaller(Server(answers: answers))) }

  @Test func onlyWhatWasResolvedCounts() async throws {
    let answer = #"[{"id":"a","success":true},{"id":"b","success":false,"error":"not_found"}]"#
    #expect(try await calls(["duplicates/resolve": answer]).resolve([]) == ["a"])
  }

  @Test func whatWasSkippedIsNamedWithItsReason() async throws {
    let answer = #"{"trashed":["t"],"favorited":2,"kept":3,"skipped":[{"id":"x","reason":"out_of_scope"}]}"#
    let done = try await calls(["cleanup/commit": answer]).commit(CleanupCommit(.rewind))
    let want = CleanupCommitted(trashed: ["t"], favorited: 2, kept: 3, skipped: [CleanupSkipped(id: "x", reason: "out_of_scope")])
    #expect(done == want)
  }

  @Test func countsSayHowFarTheAnalysisIs() async throws {
    let some = calls([
      "cleanup/queues/blurry/count": #"{"count":1,"bytes":2.5,"analysedPercent":42.5}"#,
      "cleanup/trash": #"{"count":3,"bytes":4}"#,
    ])
    #expect(try await some.count(.blurry) == CleanupCount(count: 1, bytes: 2.5, analysedPercent: 42.5))
    #expect(try await some.trash() == CleanupCount(count: 3, bytes: 4))
  }

  @Test func aCoverIsTheFirstPhoto() async throws {
    func photo(_ id: String) -> String {
      #"{"id":"\#(id)","type":"IMAGE","originalFileName":"","localDateTime":"","thumbhash":null,"width":null,"height":null,"duration":null,"fileSize":0,"isFavorite":false,"inAlbum":false,"city":null,"kept":false}"#
    }
    let page = #"{"items":[\#(photo("a")),\#(photo("b"))],"groups":[],"nextCursor":null}"#
    #expect(try await calls(["cleanup/queues/blurry": page]).cover(.blurry)?.id == "a")
    #expect(try await calls(["cleanup/queues/blurry": #"{"items":[],"groups":[],"nextCursor":null}"#]).cover(.blurry) == nil)
  }

  @Test func detailsMakeDoWithHalf() async throws {
    let nothing = await calls([:]).details("x")
    #expect(nothing.asset == nil && nothing.albums == nil)
    let none = await calls(["albums": "[]"]).details("x")
    #expect(none.asset == nil && none.albums?.isEmpty == true)
  }
}
