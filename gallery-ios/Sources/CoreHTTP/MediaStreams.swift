import CoreAPI
import CoreModel
import Foundation

/// A part of a video, as it comes.
public struct MediaPart: Sendable {
  /// Of the whole file; nil when the server did not say.
  public let total: Int64?
  /// The first byte that comes.
  public let start: Int64
  /// How many come; nil when the server did not say.
  public let length: Int64?
  /// It gives parts of it.
  public let isRanged: Bool
  public let type: String?
  public let body: BodyStream
}

extension ServerConnection {
  /// A video from byte `start` on, at most `count` of it. The server may keep it elsewhere: then it is fetched there without
  /// anything of the session, by the rules of every image (`media`). Throws `AppError`. The body must be read or cancelled.
  public func video(_ session: Session, _ path: [String], from start: Int64 = 0, count: Int64? = nil) async throws -> MediaPart {
    try await media(session, path, query: [], accept: "video/*,*/*", from: start, count: count)
  }

  /// A file of a photo, of any size, from byte `start` on. By the rules of `video`.
  public func file(
    _ session: Session, _ path: [String], query: [(String, [String])] = [], from start: Int64 = 0
  ) async throws -> MediaPart {
    try await media(session, path, query: query, accept: "*/*", from: start, count: nil)
  }

  private func media(
    _ session: Session, _ path: [String], query: [(String, [String])], accept: String, from start: Int64, count: Int64?
  ) async throws -> MediaPart {
    do {
      let ready = try await prepare(session)
      var asked = Outgoing(url: ready.endpoint.appending(path, query: query).clean, scope: ready.scope)
      let last = count.map { String(start + max($0, 1) - 1) } ?? ""
      asked.headers = [("Accept", accept), ("Range", "bytes=\(start)-\(last)"), ("Accept-Encoding", "identity")]
      let first = try await proceeding(asked.url, ready.active) { try await wire.stream(asked, watch: reach?.watch) }
      do {
        if first.0.isRedirect {
          first.1.cancel()
          reach?.answered()
          return try await elsewhere(first.0, asked, ready.endpoint)
        }
        return try part(try judge(first.0, ready.active), first.1, from: start)
      } catch {
        first.1.cancel()
        throw error
      }
    } catch let error as ServerUnavailable {
      throw error.error
    } catch is URLError {
      throw network.isConnected ? AppError.unreachable : AppError.offline
    }
  }

  /// What is said there is not the server's word about itself or the session.
  private func elsewhere(_ first: Answer, _ asked: Outgoing, _ endpoint: ServerURL) async throws -> MediaPart {
    var answer = first
    var from = endpoint
    for _ in 0..<Self.maxHops {
      guard let next = await hop(answer, asked, from: from, endpoint) else { throw AppError.unreachable }
      // Nobody asks there whether it still answers: it has until the answer begins, as long as any request has.
      let (there, body) = try await wire.stream(next) { [timers] giveUp in timers.after(Self.hopPatience, giveUp) }
      do {
        guard there.isRedirect else {
          if there.isForeign || there.code == 401 { throw AppError.unreachable }
          return try part(there, body, from: Self.start(asked))
        }
      } catch {
        body.cancel()
        throw error
      }
      body.cancel()
      (answer, from) = (there, next.url)
    }
    throw AppError.unreachable
  }

  /// As `Wire.request`'s system timeout.
  static let hopPatience = 60.0

  private static func start(_ asked: Outgoing) -> Int64 {
    asked.headers.first { $0.0 == "Range" }.flatMap { Int64($0.1.dropFirst(6).prefix { $0 != "-" }) } ?? 0
  }

  private func part(_ answer: Answer, _ body: BodyStream, from start: Int64) throws -> MediaPart {
    let response = answer.response
    let type = response.value(forHTTPHeaderField: "Content-Type")
    let length = response.value(forHTTPHeaderField: "Content-Length").flatMap { Int64($0) }.flatMap { $0 >= 0 ? $0 : nil }
    switch answer.code {
    case 206:
      guard let range = ContentRange(response.value(forHTTPHeaderField: "Content-Range") ?? ""), range.start == start else {
        throw AppError.unreachable
      }
      let count = range.end - range.start + 1
      return MediaPart(total: range.total, start: range.start, length: count, isRanged: true, type: type, body: body)
    case 200: return MediaPart(total: length, start: 0, length: length, isRanged: false, type: type, body: body)
    // Nothing is there any more: the end of the file.
    case 416: throw AppError.gone
    default: throw AppError(code: answer.code, body: Data())
    }
  }
}

/// `bytes 0-99/1000`, and `*` for a size nobody knows.
struct ContentRange: Equatable {
  let start: Int64, end: Int64
  let total: Int64?

  init?(_ text: String) {
    let words = text.split(separator: " ")
    guard words.count == 2, words[0].lowercased() == "bytes" else { return nil }
    let sides = words[1].split(separator: "/", omittingEmptySubsequences: false)
    guard sides.count == 2 else { return nil }
    let ends = sides[0].split(separator: "-", omittingEmptySubsequences: false).map { Int64($0) }
    guard ends.count == 2, let a = ends[0], let b = ends[1], a >= 0, b >= a else { return nil }
    let total = Int64(sides[1])
    guard sides[1] == "*" || (total.map { $0 > b } ?? false) else { return nil }
    (start, end, self.total) = (a, b, total)
  }
}
