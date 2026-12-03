import CoreAPI
import CoreModel
import Foundation

/// The largest answer of each kind that is taken, and how long it may take as a whole. A picture of the server's own making is
/// far below either.
public enum MediaLimit: Sendable {
  case thumbnail, preview, original

  public var bytes: Int {
    switch self {
    case .thumbnail: 4 << 20
    case .preview: 32 << 20
    case .original: 256 << 20
    }
  }

  var seconds: Double {
    switch self {
    case .thumbnail: 45
    case .preview: 120
    case .original: 900
    }
  }
}

extension ServerConnection {
  /// The bytes of a picture. Throws `AppError`.
  public func picture(_ session: Session, _ path: [String], query: [(String, [String])], _ limit: MediaLimit) async throws -> Data {
    try await answering(isOffline: { !network.isConnected }) {
      let answer = try await media(
        session, path, query: query, headers: [("Accept", "image/*")], limit: limit.bytes, deadline: limit.seconds
      )
      // Where the server keeps it says nothing about whether it is there: an address may have run out on the way.
      let isElsewhere = address(of: session).flatMap { ServerURL($0) }.map { !$0.sameOrigin(answer.url) } ?? true
      if isElsewhere, !(200..<300).contains(answer.code) { throw AppError.unreachable }
      return answer
    }
  }
}

extension NetworkUse {
  /// For what nobody asked for.
  public var costsNothing: Bool { !isCellular && !isExpensive && !isConstrained }
}
