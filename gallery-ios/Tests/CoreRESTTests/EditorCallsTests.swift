import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What the editor sends, as `AssetService.editAsset`, `GalleryAssetController` and web's `RotateAction` take it, and what
/// it makes of older servers' answers.
struct EditorCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = RemoteId("11111111-1111-1111-1111-111111111111")!
  static let b = RemoteId("22222222-2222-2222-2222-222222222222")!
  static let c = RemoteId("33333333-3333-3333-3333-333333333333")!

  private func body(_ r: ApiRequest) -> String { r.body.flatMap { String(data: $0, encoding: .utf8) } ?? "" }

  @Test func editsGoAsTheServerTakesThem() async throws {
    let server = Server { _ in "{}" }
    let calls = EditorCalls(ApiCaller(server))
    try await calls.setEdits(Self.a, [.crop(PixelRect(x: 1, y: 2, width: 30, height: 40)), .mirror(.horizontal), .rotate(270)])
    try await calls.removeEdits(Self.a)
    let sent = server.requests
    #expect(sent[0].method == "PUT" && sent[0].path == ["assets", Self.a.description, "edits"])
    #expect(body(sent[0]) == #"{"edits":[{"action":"crop","parameters":{"height":40,"width":30,"x":1,"y":2}},{"action":"mirror","parameters":{"axis":"horizontal"}},{"action":"rotate","parameters":{"angle":270}}]}"#)
    #expect(sent[1].method == "DELETE" && sent[1].path == ["assets", Self.a.description, "edits"] && sent[1].body == nil)
  }

  /// An action of a newer server, or parameters this app does not read, are seen, so nothing is sent back without them.
  @Test func unknownEditsAreSeenNotDropped() async throws {
    let answer = #"{"assetId":"\#(Self.a)","edits":[{"id":"x","action":"crop","parameters":{"x":0,"y":0,"width":5,"height":6}},{"id":"y","action":"sharpen","parameters":{"amount":3}},{"id":"z","action":"rotate","parameters":{"angle":45}}]}"#
    let list = try await EditorCalls(ApiCaller(Server { _ in answer })).edits(Self.a)
    #expect(list.edits == [.crop(PixelRect(x: 0, y: 0, width: 5, height: 6))])
    #expect(list.hasUnknown)
    let plain = try await EditorCalls(ApiCaller(Server { _ in #"{"edits":[{"action":"mirror","parameters":{"axis":"vertical"}}]}"# })).edits(Self.a)
    #expect(plain == EditList([.mirror(.vertical)]))
  }

  @Test func adjustAndTrimGoToGallerysEndpoints() async throws {
    let server = Server { r in
      switch (r.method, r.path.last) {
      case ("GET", "adjust"): #"{"exposure":12.5,"contrast":-3,"saturation":0,"invert":true}"#
      case ("GET", "trim"): nil
      default: "{}"
      }
    }
    let calls = EditorCalls(ApiCaller(server))
    #expect(try await calls.adjust(Self.a) == AdjustRead(ImageAdjust(exposure: 12.5, contrast: -3, invert: true)), "an older server")
    #expect(try await calls.trim(Self.a) == nil, "404 is a video that is not trimmed")
    try await calls.setAdjust(Self.a, ImageAdjust(exposure: 10, saturation: -20), AdjustSupport())
    try await calls.removeAdjust(Self.a)
    try await calls.setTrim(Self.a, start: 1.5, end: 4)
    try await calls.removeTrim(Self.a)
    let sent = server.requests.dropFirst(2).map { "\($0.method) \($0.path.joined(separator: "/")) \(body($0))" }
    let id = Self.a.description
    #expect(sent == [
      #"PUT assets/\#(id)/adjust {"contrast":0,"exposure":10,"invert":false,"saturation":-20}"#,
      "DELETE assets/\(id)/adjust ",
      #"PUT assets/\#(id)/trim {"endTime":4,"startTime":1.5}"#,
      "DELETE assets/\(id)/trim ",
    ])
    let trimmed = Server { _ in #"{"startTime":1,"endTime":3.5,"originalDuration":9.25}"# }
    #expect(try await EditorCalls(ApiCaller(trimmed)).trim(Self.a) == TrimRead(start: 1, end: 3.5, originalDuration: 9.25))
  }

  @Test func aServerIsSentWhatItsAnswerKnows() async throws {
    let answer = #"{"exposure":0,"contrast":0,"saturation":0,"invert":false,"highlights":-20,"shadows":0,"warmth":7,"tint":0,"vibrance":0,"fade":5,"vignette":0"#
    let looks = try await EditorCalls(ApiCaller(Server { _ in answer + "}" })).adjust(Self.a)
    #expect(looks == AdjustRead(ImageAdjust([.highlights: -20, .warmth: 7, .fade: 5]), support: AdjustSupport(looks: true)))
    let all = try await EditorCalls(ApiCaller(Server { _ in answer + #","straighten":-2.5,"blur":40}"# })).adjust(Self.a)
    #expect(all.adjust.straighten == -2.5 && all.support == AdjustSupport(looks: true, straighten: true, hasMore: true))
    let server = Server { _ in "{}" }
    let calls = EditorCalls(ApiCaller(server))
    try await calls.setAdjust(Self.a, all.adjust, looks.support)
    try await calls.setAdjust(Self.a, all.adjust, all.support)
    let sent = server.requests.map(body)
    #expect(sent[0].contains(#""warmth":7"#) && !sent[0].contains("straighten"))
    #expect(sent[1].contains(#""straighten":-2.5"#) && !sent[1].contains("blur"))
  }

  @Test func whoMayEditIsAskedAndOnlyWhatWasAskedCounts() async throws {
    let server = Server { _ in #"{"editableAssetIds":["\#(Self.a)","\#(Self.c)","nonsense"]}"# }
    let calls = EditorCalls(ApiCaller(server))
    #expect(try await calls.editable([Self.a, Self.b]) == [Self.a])
    #expect(body(server.requests[0]) == #"{"assetIds":["\#(Self.a)","\#(Self.b)"]}"#)
    #expect(server.requests[0].method == "POST" && server.requests[0].path == ["assets", "editable"])
    #expect(try await calls.editable([]) == [] && server.requests.count == 1, "nothing asked for nothing")
  }

  @Test func aPhotoIsReadAsTheServerJudgesIt() async throws {
    func read(_ json: String) async throws -> EditableAsset { try await EditorCalls(ApiCaller(Server { _ in json })).asset(Self.a) }
    let image = try await read(#"{"type":"IMAGE","ownerId":"\#(Self.b)","canEdit":true,"originalFileName":"a.jpg","originalPath":"x/a.jpg","exifInfo":{"exifImageWidth":4000,"exifImageHeight":3000,"orientation":"6"}}"#)
    #expect(image.kind == .image && image.owner == Self.b && image.canEdit == true)
    #expect(image.size == PixelSize(width: 3000, height: 4000), "sideways by its EXIF orientation")
    #expect(try await read(#"{"type":"IMAGE","livePhotoVideoId":"\#(Self.c)"}"#).kind == .motion)
    #expect(try await read(#"{"type":"IMAGE","originalFileName":"a.GIF"}"#).kind == .animated)
    #expect(try await read(#"{"type":"IMAGE","originalFileName":"a.insp"}"#).kind == .unsupported)
    #expect(try await read(#"{"type":"IMAGE","originalFileName":"a.jpg","exifInfo":{"projectionType":"EQUIRECTANGULAR"}}"#).kind == .unsupported)
    #expect(try await read(#"{"type":"IMAGE","originalPath":"up/a.svg"}"#).kind == .unsupported)
    // Stock Immich: no canEdit, the length in milliseconds or, older, as a clock.
    let video = try await read(#"{"type":"VIDEO","duration":12500,"isTrashed":true,"visibility":"locked"}"#)
    #expect(video.kind == .video && video.canEdit == nil && video.durationSeconds == 12.5 && video.isTrashed && video.isLocked)
    #expect(try await read(#"{"type":"VIDEO","duration":"0:01:02.500000"}"#).durationSeconds == 62.5)
    #expect(try await read(#"{"type":"VIDEO","duration":"soon"}"#).durationSeconds == nil)
    #expect(try await read(#"{"type":"IMAGE","exifInfo":{"exifImageWidth":"wide"}}"#).size.isEmpty, "one odd field takes nothing else")
  }

  @Test func theServersFactsSayWhatItsEditorHas() {
    #expect(ServerFacts().editorSupport == .none, "nothing before the server was heard")
    let gallery = ServerFacts(version: ServerVersion(5, 11, 1), features: ServerFeatures(syncRequestTypes: ["AssetEditsV1"]))
    #expect(gallery.editorSupport == EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true))
    #expect(ServerFacts(version: ServerVersion(3, 4, 2)).editorSupport == EditorSupport(edits: true))
    #expect(ServerFacts(version: ServerVersion("5.9.0-rc.0")).editorSupport.trim)
    #expect(!ServerFacts(version: ServerVersion("5.9.0-rc.0")).editorSupport.adjust)
  }
}
