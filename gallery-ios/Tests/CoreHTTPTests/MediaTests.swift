@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

@Suite(.timeLimit(.minutes(1)))
struct MediaTests {
  private func rig() async throws -> (ConnectionRig, Session) {
    let rig = try await ConnectionRig()
    return (rig, try await rig.signIn())
  }

  private func failure(_ work: () async throws -> Data) async -> String? {
    do {
      _ = try await work()
      return nil
    } catch {
      return kind(error)
    }
  }

  @Test func aPictureComesFromTheServerWithTheSessionsToken() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/assets/1/thumbnail", Reply(headers: [("Content-Type", "image/webp")], body: Data([1, 2, 3])))
    let data = try await rig.connection.picture(session, ["assets", "1", "thumbnail"], query: [("size", ["preview"]), ("c", ["a+/="])], .thumbnail)
    #expect(data == Data([1, 2, 3]))
    let request = try #require(rig.server.sent("/api/assets/1/thumbnail").first)
    #expect(request.cookie.contains("a-token") && request.query == "size=preview&c=a%2B/%3D" || request.query == "size=preview&c=a%2B%2F%3D")
    #expect(request["Accept"] == "image/*")
  }

  @Test func oneThatIsTooLargeIsNotTakenToItsEnd() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/x", Reply(headers: [("Content-Type", "image/png")], body: Data(repeating: 1, count: MediaLimit.thumbnail.bytes + 1)))
    #expect(await failure { try await rig.connection.picture(session, ["x"], query: [], .thumbnail) } == "unreachable")
    #expect(try await rig.connection.picture(session, ["x"], query: [], .preview).count == MediaLimit.thumbnail.bytes + 1)
  }

  @Test func whatTheServerSaysAboutAPictureIsTold() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/gone", .json(#"{"message":"Not found"}"#, 404))
    rig.server.set("/api/forbidden", .json(#"{"message":"Not found or no asset.view access"}"#, 403))
    rig.server.set("/api/page", .page())
    #expect(await failure { try await rig.connection.picture(session, ["gone"], query: [], .thumbnail) } == "gone")
    #expect(await failure { try await rig.connection.picture(session, ["forbidden"], query: [], .thumbnail) } == "forbidden")
    #expect(await failure { try await rig.connection.picture(session, ["page"], query: [], .thumbnail) } == "unreachable")
  }

  /// A storage whose signed address ran out says 403, which is not the server's word that the photo may not be seen.
  @Test func whatTheStorageRefusesMayYetWork() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/x", .redirect(rig.other.url("/bucket/x"), 302))
    for code in [403, 404] {
      rig.other.set("/bucket/x", Reply(code: code, headers: [("Content-Type", "application/xml")], body: Data("<Error/>".utf8)))
      #expect(await failure { try await rig.connection.picture(session, ["x"], query: [], .thumbnail) } == "unreachable", "\(code)")
    }
    rig.other.set("/bucket/x", Reply(headers: [("Content-Type", "image/webp")], body: Data([7])))
    #expect(try await rig.connection.picture(session, ["x"], query: [], .thumbnail) == Data([7]))
    #expect(rig.other.requests.allSatisfy { $0.cookie.isEmpty })
  }

  @Test func theLimitHoldsWhereTheServerSendsItTo() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/x", .redirect(rig.other.url("/bucket/x"), 302))
    rig.other.set("/bucket/x", Reply(headers: [("Content-Type", "image/png")], body: Data(repeating: 1, count: MediaLimit.thumbnail.bytes + 1)))
    #expect(await failure { try await rig.connection.picture(session, ["x"], query: [], .thumbnail) } == "unreachable")
  }

  @Test func aBodyNamesItsType() async throws {
    let (rig, session) = try await rig()
    rig.server.set("/api/x", .json("{}"))
    let request = ApiRequest(method: "POST", path: ["x"], body: Data("a".utf8), contentType: "multipart/form-data; boundary=b")
    _ = try await rig.connection.transport(session).execute(request)
    _ = try await rig.connection.transport(session).execute(ApiRequest(method: "POST", path: ["x"], body: Data("{}".utf8)))
    #expect(rig.server.sent("/api/x").map { $0["Content-Type"] } == ["multipart/form-data; boundary=b", "application/json"])
  }
}
