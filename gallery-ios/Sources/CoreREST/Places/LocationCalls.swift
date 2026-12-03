import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// Where photos were taken, written to the server (24.4): the bulk endpoint, for one photo as for many, as Flutter sends it
/// (`asset_api.repository.dart` `updateLocation`). Places are read from what was synced, so this is the one call of the slice.
public struct LocationCalls: LocationServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func setLocation(_ assets: [RemoteId], _ at: Coordinate) async throws {
    guard !assets.isEmpty else { return }
    let body = try caller.encode(JSONValue.object([
      "ids": .array(assets.map { .string($0.description) }), "latitude": .double(at.latitude), "longitude": .double(at.longitude),
    ]))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets"], body: body))
  }
}
