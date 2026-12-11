import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// The folder view's calls (36.1), as `FolderApiRepository` makes them, read so that no row breaks the list.
struct FolderCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = "11111111-1111-1111-1111-111111111111"
  static let b = "22222222-2222-2222-2222-222222222222"

  @Test func pathsAreTheServersAsTheyCame() async throws {
    let server = Server { _ in #"["/mnt/photos","/mnt/ש/דוד","/mnt/🐈 cats",42,null,"relative/x"]"# }
    let paths = try await FolderCalls(ApiCaller(server)).paths()
    #expect(paths == ["/mnt/photos", "/mnt/ש/דוד", "/mnt/🐈 cats", "relative/x"])
    let sent = try #require(server.requests.first)
    #expect(sent.method == "GET" && sent.path == ["view", "folder", "unique-paths"] && sent.query.isEmpty)
  }

  @Test func anEmptyAnswerIsNoFolderAndAnythingElseFails() async throws {
    #expect(try await FolderCalls(ApiCaller(Server { _ in "" })).paths().isEmpty)
    await #expect(throws: AppError.self) { try await FolderCalls(ApiCaller(Server { _ in #"{"a":1}"# })).paths() }
    await #expect(throws: AppError.self) { try await FolderCalls(ApiCaller(Server { _ in nil })).paths() }
  }

  @Test func photosAreAskedByPathAndReadRowByRow() async throws {
    let server = Server { _ in
      #"""
      [{"id":"\#(Self.a)","originalFileName":"a.jpg","fileCreatedAt":"2024-01-02T03:04:05.000Z","type":"IMAGE",
        "visibility":"timeline","isTrashed":false,"exifInfo":{"fileSizeInByte":2048}},
       {"id":"\#(Self.b)","originalFileName":"b.mov","fileCreatedAt":"bad","type":"VIDEO"},
       {"originalFileName":"no id"}, {"id":"x"}, 7]
      """#
    }
    let photos = try await FolderCalls(ApiCaller(server)).photos(in: "mnt/ש & #?")
    #expect(photos == [
      FolderPhoto(id: RemoteId(Self.a)!, name: "a.jpg", createdAt: 1_704_164_645_000, fileSize: 2048),
      FolderPhoto(id: RemoteId(Self.b)!, name: "b.mov", createdAt: 0, isVideo: true),
    ])
    let sent = try #require(server.requests.first)
    #expect(sent.method == "GET" && sent.path == ["view", "folder"])
    #expect(PeopleCallsTests.value(sent, "path") == ["mnt/ש & #?"])
  }

  /// The server lists only the timeline's; a locked, archived or trashed photo that came anyway never shows.
  @Test func onlyTimelinePhotosAreKept() async throws {
    let server = Server { _ in
      #"""
      [{"id":"\#(Self.a)","visibility":"locked"},{"id":"\#(Self.a)","visibility":"archive"},
       {"id":"\#(Self.a)","visibility":"hidden"},{"id":"\#(Self.a)","visibility":"timeline","isTrashed":true},
       {"id":"\#(Self.b)","visibility":"timeline"}]
      """#
    }
    #expect(try await FolderCalls(ApiCaller(server)).photos(in: "/").map(\.id) == [RemoteId(Self.b)!])
  }
}
