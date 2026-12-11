import Foundation

/// One call to the server's API. `path` is its segments below `/api`, not yet encoded.
public struct ApiRequest: Sendable {
  public let method: String
  public let path: [String]
  /// Nil values are left out; a repeated name is a list.
  public let query: [(String, [String])]
  public let body: Data?
  public let contentType: String

  public init(
    method: String, path: [String], query: [(String, [String])] = [], body: Data? = nil, contentType: String = "application/json"
  ) {
    self.method = method
    self.path = path
    self.query = query
    self.body = body
    self.contentType = contentType
  }
}

/// Sends a request for the current session and returns the body of a successful answer. Throws `AppError`.
public protocol HTTPTransport: Sendable {
  func execute(_ request: ApiRequest) async throws -> Data
}
