import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The stickers someone uploaded (`/stickers`). A server that does not know them answers 404, and then none are offered.
extension StickerCalls {
  public init(_ caller: ApiCaller, picture: @escaping @Sendable (_ id: String) async throws -> Data) {
    self.init(
      list: {
        let all: [WireSticker] = try await caller.fetch(ApiRequest(method: "GET", path: ["stickers"]))
        return all.map(\.id)
      },
      picture: picture,
      add: { png in
        let body = try caller.encode(JSONValue.object(["picture": .string(png.base64EncodedString())]))
        let made: WireSticker = try await caller.fetch(ApiRequest(method: "POST", path: ["stickers"], body: body))
        return made.id
      },
      remove: { try await caller.send(ApiRequest(method: "DELETE", path: ["stickers", $0])) }
    )
  }
}

struct WireSticker: Decodable { var id: String }
