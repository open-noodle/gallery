import CoreAPI
import CoreModel
import Foundation

/// JSON calls to a server nobody is signed in to yet, or whose session is being given back.
package struct SignInTransport: HTTPTransport {
  private let wire: Wire
  private let endpoint: ServerURL
  private let scope: RequestScope
  private let network: any NetworkState
  private static let deadline = 30.0

  /// `guardian` holds it to where the user was when they asked for this.
  package init(
    _ wire: Wire, _ network: any NetworkState, _ endpoint: ServerURL, headers: [CustomHeader], token: String?,
    cookies: ProxyCookies?, guardian: Guardian
  ) {
    self.wire = wire
    self.network = network
    self.endpoint = endpoint
    scope = RequestScope(server: endpoint, headers: headers, token: token, cookies: cookies?.epoch(), guardian: guardian)
  }

  package func execute(_ request: ApiRequest) async throws -> Data {
    let needsBody = ["POST", "PUT", "PATCH"].contains(request.method)
    var outgoing = Outgoing(
      url: endpoint.appending(request.path, query: request.query).clean, method: request.method,
      body: request.body ?? (needsBody ? Data() : nil), scope: scope, deadline: Self.deadline
    )
    if request.body != nil { outgoing.headers.append(("Content-Type", "application/json")) }
    return try await answering(isOffline: { !network.isConnected }) { try await wire.send(outgoing) }
  }
}
