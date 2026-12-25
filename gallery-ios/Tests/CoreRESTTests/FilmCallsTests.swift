@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

private final class FilmTransport: HTTPTransport {
  let answer: Result<String, AppError>
  let sent = Shared<[ApiRequest]>([])
  init(_ answer: Result<String, AppError>) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    sent.change { $0.append(request) }
    return Data(try answer.get().utf8)
  }
}

struct FilmCallsTests {
  private func calls(_ answer: Result<String, AppError>) -> (FilmCalls, FilmTransport) {
    let transport = FilmTransport(answer)
    return (FilmCalls(ApiCaller(transport)), transport)
  }

  @Test func sendsAFormWithThePhotosInTheirOrder() async throws {
    var order = FilmOrder(photos: [.number(3), .number(1), .number(2)], shape: .portrait, hold: 2.1429)
    order.title = "Iceland"
    order.titlePicture = Data([1, 2])
    order.music = Data([0xFF, 0x0D, 0x0A])
    order.loopSamples = 755_968
    let (calls, transport) = calls(.success(#"{"id":"\#(RemoteId.number(9))","title":"Iceland","status":"making","assetId":null}"#))
    let film = try await calls.make(order)
    #expect(film == MadeFilm(id: .number(9), title: "Iceland", stage: .making))
    let request = try #require(transport.sent.value.first)
    #expect(request.method == "POST" && request.path == ["films"])
    let boundary = try #require(request.contentType.split(separator: "=").last.map(String.init))
    #expect(request.contentType == "multipart/form-data; boundary=\(boundary)")
    let head = { (name: String) in "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"" }
    var form = Data()
    for (name, value) in [
      ("assetIds", #"["\#(RemoteId.number(3))","\#(RemoteId.number(1))","\#(RemoteId.number(2))"]"#), ("shape", "portrait"), ("hold", "2.1429"),
      ("title", "Iceland"), ("loopSamples", "755968"),
    ] { form += Data("\(head(name))\r\n\r\n\(value)\r\n".utf8) }
    form += Data("\(head("music")); filename=\"music\"\r\nContent-Type: application/octet-stream\r\n\r\n".utf8) + [0xFF, 0x0D, 0x0A] + Data("\r\n".utf8)
    form += Data("\(head("titlePicture")); filename=\"title.png\"\r\nContent-Type: image/png\r\n\r\n".utf8) + [1, 2] + Data("\r\n--\(boundary)--\r\n".utf8)
    #expect(request.body == form)
  }

  @Test func sendsWhichPartOfItsVideosIsShown() {
    var order = FilmOrder(photos: [.number(1), .number(2), .number(3)], shape: .square, hold: 3)
    #expect(!String(decoding: FilmCalls.form(order, "b"), as: UTF8.self).contains("clip"), "a server from before videos knows neither field")
    order.clips = [.init(.number(2), start: 4.5, holds: 2), .init(.number(3), start: 0, holds: 1)]
    order.clipSound = false
    let form = String(decoding: FilmCalls.form(order, "b"), as: UTF8.self), head = "\r\nContent-Disposition: form-data; name="
    let clips = #"[{"assetId":"\#(RemoteId.number(2))","start":4.5,"holds":2},{"assetId":"\#(RemoteId.number(3))","start":0.0,"holds":1}]"#
    #expect(form.contains("\(head)\"clips\"\r\n\r\n\(clips)\r\n") && form.contains("\(head)\"clipSound\"\r\n\r\nfalse\r\n"))
  }

  @Test func aSilentFilmWithoutATitleSendsNeither() {
    let form = String(decoding: FilmCalls.form(FilmOrder(photos: [.number(1)], shape: .square, hold: 3), "b"), as: UTF8.self)
    #expect(form.components(separatedBy: "name=").count == 4 && form.hasSuffix("--b--\r\n"))
  }

  @Test func readsHowFarFilmsAreAndLeavesOutWhatItCannotShow() async throws {
    let id = { (n: UInt64) in "\(RemoteId.number(n))" }
    let (calls, transport) = calls(.success("""
      [{"id":"\(id(1))","title":"A","status":"making","assetId":null},{"id":"\(id(2))","title":"B","status":"ready","assetId":"\(id(8))"},
       {"id":"\(id(3))","title":"deleted since","status":"ready","assetId":null},{"id":"\(id(4))","status":"failed"},
       {"id":"\(id(5))","title":"later","status":"dreaming"},7]
      """))
    #expect(try await calls.films() == [
      MadeFilm(id: .number(1), title: "A", stage: .making), MadeFilm(id: .number(2), title: "B", stage: .ready(.number(8))),
      MadeFilm(id: .number(4), title: "", stage: .failed),
    ])
    #expect(transport.sent.value.map { $0.method } == ["GET"])
  }

  @Test func aServerWithoutFilmsSaysSoAndOtherFailuresStayWhatTheyAre() async {
    let order = FilmOrder(photos: [.number(1)], shape: .square, hold: 3)
    await #expect { try await calls(.failure(.gone)).0.films() } throws: { if case AppError.unsupported = $0 { true } else { false } }
    await #expect { try await calls(.failure(.gone)).0.make(order) } throws: { if case AppError.unsupported = $0 { true } else { false } }
    await #expect { try await calls(.failure(.offline)).0.films() } throws: { if case AppError.offline = $0 { true } else { false } }
    await #expect { try await calls(.success("{}")).0.make(order) } throws: { if case AppError.bug = $0 { true } else { false } }
  }
}
