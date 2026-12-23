import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// The app's check of a widget's photo with the server (`specs/2026-12-15-native-widgets-design.md`, "What may be shown"): a photo
/// locked, hidden or trashed elsewhere, or no longer there, may not be shown; a server that does not answer says nothing.
struct WidgetCheckTests {
  private final class Server: HTTPTransport, @unchecked Sendable {
    let answer: Result<String, AppError>
    var sent: [ApiRequest] = []
    init(_ answer: Result<String, AppError>) { self.answer = answer }

    func execute(_ request: ApiRequest) async throws -> Data {
      sent.append(request)
      return Data(try answer.get().utf8)
    }
  }

  private static let photo = RemoteId(high: 1, low: 2)

  private func asset(_ fields: String) -> String { #"{"id":"\#(Self.photo)","type":"IMAGE"\#(fields)}"# }

  @Test(arguments: [
    (#","visibility":"timeline","isTrashed":false"#, true), (#","visibility":"archive","isTrashed":false"#, true),
    // An older server says archived only.
    (#","isArchived":true"#, true), ("", true),
    (#","visibility":"locked","isTrashed":false"#, false), (#","visibility":"hidden","isTrashed":false"#, false),
    (#","visibility":"timeline","isTrashed":true"#, false),
  ])
  func whatTheServerSaysOfThePhoto(_ fields: String, _ shows: Bool) async {
    let server = Server(.success(asset(fields)))
    #expect(await ServerAssetCalls(ApiCaller(server)).mayShowOnWidget(Self.photo) == shows)
    #expect(server.sent.map { "\($0.method) \($0.path.joined(separator: "/"))" } == ["GET assets/\(Self.photo)"])
  }

  /// Not there, or no longer the viewer's (a Space left): gone. Unreachable, offline, signed out or an answer that is not one:
  /// not known.
  @Test func goneIsNotUnreachable() async {
    for error in [AppError.validation("Not found or no asset.read access"), .gone, .forbidden] {
      #expect(await ServerAssetCalls(ApiCaller(Server(.failure(error)))).mayShowOnWidget(Self.photo) == false, "\(error)")
    }
    for error in [AppError.offline, .unreachable, .unauthorized, .localNetworkNotAllowed, .unverifiedNetwork] {
      #expect(await ServerAssetCalls(ApiCaller(Server(.failure(error)))).mayShowOnWidget(Self.photo) == nil, "\(error)")
    }
    #expect(await ServerAssetCalls(ApiCaller(Server(.success("[]")))).mayShowOnWidget(Self.photo) == nil)
    #expect(await ServerAssetCalls(ApiCaller(Server(.success(#"{"id":"other"}"#)))).mayShowOnWidget(Self.photo) == nil)
  }
}
