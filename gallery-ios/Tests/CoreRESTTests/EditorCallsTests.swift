import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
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

  @Test func aPortraitIsSentToAServerThatKnowsIt() async throws {
    @Sendable func answer(_ light: String) -> String {
      #"{"exposure":0,"contrast":0,"saturation":0,"invert":false,"highlights":0,"straighten":0,"blur":40,"backdrop":-10,"focus":88,"light":"\#(light)","lightStrength":70,"lightX":0.25,"lightY":0.5,"lightSize":0.125}"#
    }
    let read = try await EditorCalls(ApiCaller(Server { _ in answer("stageMono") })).adjust(Self.a)
    let portrait = Portrait(blur: 40, backdrop: -10, focus: 88, light: .stageMono, lightStrength: 70, lightX: 0.25, lightY: 0.5, lightSize: 0.125)
    #expect(read.adjust.portrait == portrait && read.support == AdjustSupport(looks: true, straighten: true, portrait: true))
    let newer = try await EditorCalls(ApiCaller(Server { _ in answer("neon") })).adjust(Self.a)
    #expect(newer.adjust.portrait == .none && !newer.support.portrait && newer.support.hasMore, "a light from a newer server is left alone")

    let server = Server { _ in "{}" }
    try await EditorCalls(ApiCaller(server)).setAdjust(Self.a, read.adjust, read.support)
    try await EditorCalls(ApiCaller(server)).setAdjust(Self.a, newer.adjust, newer.support)
    let sent = server.requests.map(body)
    #expect(sent[0].contains(#""light":"stageMono","lightSize":0.125,"lightStrength":70,"lightX":0.25,"lightY":0.5"#) && sent[0].contains(#""focus":88"#))
    #expect(!sent[1].contains("light\"") && !sent[1].contains("blur"))
  }

  @Test func aCopyIsSentWhatItIsMadeOf() async throws {
    let answers = Mutex([#"{"id":"\#(Self.b)","stackId":"\#(Self.c)"}"#, #"{"id":"\#(Self.b)","stackId":null}"#, #"{"id":"else","stackId":null}"#])
    let server = Server { _ in answers.withLock { $0.removeFirst() } }
    let calls = EditorCalls(ApiCaller(server)), support = AdjustSupport(looks: true, straighten: true)
    #expect(try await calls.saveCopy(Self.a, [.rotate(90)], ImageAdjust(exposure: 10), support, nil) == EditCopy(id: Self.b, isStacked: true))
    #expect(try await calls.saveCopy(Self.a, [], nil, support, nil) == EditCopy(id: Self.b, isStacked: false))
    await #expect(throws: AppError.self) { try await calls.saveCopy(Self.a, [.rotate(90)], nil, support, nil) }
    let sent = server.requests
    #expect(sent[0].method == "POST" && sent[0].path == ["assets", Self.a.description, "edits", "copy"])
    let first = body(sent[0])
    #expect(first.contains(#""exposure":10"#) && first.contains(#""straighten":0"#) && !first.contains("blur"), "what the server knows")
    #expect(first.contains(#""edits":[{"action":"rotate","parameters":{"angle":90}}]"#))
    #expect(body(sent[1]) == "{}", "an empty list is refused, so none is sent")
    #expect(body(sent[2]) == #"{"edits":[{"action":"rotate","parameters":{"angle":90}}]}"#)
  }

  @Test func aDrawingIsReadAndSentWhole() async throws {
    let marks = [
      MarkupMark(.pen, points: [0.1, 0.2, 0.3, 0.4], color: "#1d7afc", width: 6, opacity: 80),
      MarkupMark(.text, points: [0.5, 0.5], width: 60, text: "Hi\nthere", font: .hand, filled: true),
      MarkupMark(.signature, points: [0.1, 0.1, 0.4, 0.2], width: 6, strokes: [[0, 0, 1, 1]]),
    ]
    let server = Server { _ in "{}" }
    let calls = EditorCalls(ApiCaller(server))
    let ink = Data([1, 2, 3]), highlight = Data([4])
    try await calls.setMarkup(Self.a, MarkupUpload(marks: marks, highlight: nil, ink: ink))
    try await calls.setMarkup(Self.a, MarkupUpload(marks: marks, highlight: highlight, ink: ink))
    try await calls.removeMarkup(Self.a)
    let sent = server.requests
    #expect(sent.map(\.method) == ["PUT", "PUT", "DELETE"] && sent.allSatisfy { $0.path == ["assets", Self.a.description, "markup"] })
    let first = body(sent[0])
    #expect(first.contains(#""ink":"AQID""#) && !first.contains("highlight\""), "no layer that is empty")
    #expect(body(sent[1]).contains(#""highlight":"BA==""#))
    #expect(!first.contains(#""filled":false"#) && !first.contains("null"), "what is not there is not sent")
    // What was sent is what a read gives back.
    let back = try await EditorCalls(ApiCaller(Server { _ in first })).markup(Self.a)
    #expect(back == MarkupRead(marks))
    let copy = Server { _ in #"{"id":"\#(Self.b)","stackId":null}"# }
    _ = try await EditorCalls(ApiCaller(copy)).saveCopy(Self.a, [], nil, AdjustSupport(), MarkupUpload(marks: [marks[0]], highlight: nil, ink: ink))
    #expect(body(copy.requests[0]).hasPrefix(#"{"markup":{"ink":"AQID","marks":[{"#))
  }

  @Test func aLensIsSentWithWhatItBendsAndAStickerByItsId() async throws {
    let marks = [
      MarkupMark(.lens, points: [0.4, 0.4, 0.6, 0.4], width: 1, lens: .tinyFace), MarkupMark(.lens, points: [0.1, 0.1, 0.2, 0.1], width: 1, lens: .cat),
      MarkupMark(.picture, points: [0.5, 0.5], width: 200, picture: Self.b.description),
    ]
    let server = Server { _ in "{}" }
    let bends = [[LensBend(points: [0.5, 0.5, 0.75, 0.5], across: 1.5, down: 0.5)], [], []]
    try await EditorCalls(ApiCaller(server)).setMarkup(Self.a, MarkupUpload(marks: marks, bends: bends, highlight: nil, ink: Data([1])))
    let sent = body(server.requests[0])
    #expect(sent.contains(#""bends":[{"across":1.5,"down":0.5,"points":[0.5,0.5,0.75,0.5]}]"#) && sent.components(separatedBy: "bends").count == 2)
    #expect(sent.contains(#""lens":"tiny_face""#) && sent.contains(#""picture":"\#(Self.b)""#))
    let answer = sent.dropLast() + #","pictures":[{"id":"\#(Self.b)","data":"AQID"}]}"#
    let back = try await EditorCalls(ApiCaller(Server { _ in String(answer) })).markup(Self.a)
    #expect(back == MarkupRead(marks, pictures: [Self.b.description: Data([1, 2, 3])]))
    let newer = String(answer).replacingOccurrences(of: #""tiny_face""#, with: #""dragon""#)
    #expect(try await EditorCalls(ApiCaller(Server { _ in newer })).markup(Self.a)?.hasUnknown == true, "a lens this app cannot draw")
  }

  @Test func theEyesOfTheFacesAreRead() async throws {
    let server = Server { _ in #"{"faces":[{"eyes":[0.1,0.2,0.3,0.2]},{"eyes":[]}]}"# }
    #expect(try await EditorCalls(ApiCaller(server)).eyes(Self.a) == [[0.1, 0.2, 0.3, 0.2]])
    #expect(server.requests[0].path == ["assets", Self.a.description, "markup", "faces"])
  }

  @Test func uploadedStickersAreListedAddedAndDeleted() async throws {
    let answers = Mutex([#"[{"id":"x"},{"id":"y"}]"#, #"{"id":"z"}"#, ""])
    let server = Server { _ in answers.withLock { $0.removeFirst() } }
    let calls = StickerCalls(ApiCaller(server)) { _ in Data() }
    #expect(try await calls.list() == ["x", "y"])
    #expect(try await calls.add(Data([1, 2, 3])) == "z")
    try await calls.remove("x")
    let sent = server.requests
    #expect(sent.map(\.method) == ["GET", "POST", "DELETE"] && sent.map(\.path) == [["stickers"], ["stickers"], ["stickers", "x"]])
    #expect(body(sent[1]) == #"{"picture":"AQID"}"#)
    await #expect(throws: (any Error).self, "404: a server without them") { try await StickerCalls(ApiCaller(Server { _ in nil })) { _ in Data() }.list() }
  }

  @Test func aDrawingOfANewerServerIsSeenNotDropped() async throws {
    func mark(_ kind: String, _ more: String = "") -> String {
      ##"{"kind":"\##(kind)","color":"#112233","width":8,"opacity":100,"points":[0.5,0.5,0.6,0.6]\##(more)}"##
    }
    func read(_ marks: String...) async throws -> MarkupRead? {
      let answer = #"{"marks":[\#(marks.joined(separator: ","))]}"#
      return try await EditorCalls(ApiCaller(Server { _ in answer })).markup(Self.a)
    }
    #expect(try await read() == MarkupRead())
    let known = MarkupMark(.oval, points: [0.5, 0.5, 0.6, 0.6], color: "#112233")
    #expect(try await read(mark("oval"), mark("sticker")) == MarkupRead([known], hasUnknown: true))
    #expect(try await read(mark("oval"), #"{"kind":"oval"}"#) == MarkupRead([known], hasUnknown: true))
    #expect(try await read(mark("text", #","text":"a","font":"gothic""#)) == MarkupRead([], hasUnknown: true))
    #expect(try await EditorCalls(ApiCaller(Server { _ in nil })).markup(Self.a) == nil, "404: a server that keeps no drawings")
  }

  @Test func facesAreReadInPartsOfThePictureTheyWereFoundIn() async throws {
    let server = Server { _ in
      #"[{"id":"x","imageWidth":200,"imageHeight":100,"boundingBoxX1":20,"boundingBoxY1":10,"boundingBoxX2":60,"boundingBoxY2":60,"person":null},"#
        + #"{"id":"y","imageWidth":0,"imageHeight":0,"boundingBoxX1":0,"boundingBoxY1":0,"boundingBoxX2":0,"boundingBoxY2":0},{"id":"z"}]"#
    }
    #expect(try await EditorCalls(ApiCaller(server)).faces(Self.a) == [UnitRect(x: 0.1, y: 0.1, width: 0.2, height: 0.5)])
    #expect(server.requests[0].path == ["faces"])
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

  @Test func theServersFactsSayWhatItsEditorHas() throws {
    #expect(ServerFacts().editorSupport == .none, "nothing before the server was heard")
    let gallery = ServerFacts(version: ServerVersion(5, 11, 1), features: ServerFeatures(syncRequestTypes: ["AssetEditsV1"]))
    #expect(gallery.editorSupport == EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true))
    #expect(ServerFacts(version: ServerVersion(3, 4, 2)).editorSupport == EditorSupport(edits: true))
    #expect(ServerFacts(version: ServerVersion("5.9.0-rc.0")).editorSupport.trim)
    #expect(!ServerFacts(version: ServerVersion("5.9.0-rc.0")).editorSupport.adjust)
    #expect(!gallery.editorSupport.copies, "a server that says nothing of copies")
    let copies = try JSONDecoder().decode(ServerFeatures.self, from: Data(#"{"editCopy":true}"#.utf8))
    #expect(ServerFacts(version: ServerVersion(6, 0, 0), features: copies).editorSupport.copies)
    let odd = try JSONDecoder().decode(ServerFeatures.self, from: Data(#"{"editCopy":"yes","map":true}"#.utf8))
    #expect(odd.editCopy == nil && odd.map == true)
  }
}
