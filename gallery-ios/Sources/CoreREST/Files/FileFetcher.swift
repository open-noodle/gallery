import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A part of a file, as it comes.
public struct FilePart: Sendable {
  public var total: Int64?
  public var start: Int64
  public var next: @Sendable () async throws -> Data?
  public var cancel: @Sendable () -> Void

  public init(
    total: Int64?, start: Int64, next: @escaping @Sendable () async throws -> Data?, cancel: @escaping @Sendable () -> Void = {}
  ) {
    self.total = total
    self.start = start
    self.next = next
    self.cancel = cancel
  }
}

/// The server's files, from a byte on. A server without parts starts at 0.
public protocol FileSource: Sendable {
  func part(_ path: [String], query: [(String, [String])], from: Int64) async throws -> FilePart
}

/// The session's server, by the rules of every request.
public struct ServerFiles: FileSource {
  private let connection: ServerConnection
  private let session: Session

  public init(_ connection: ServerConnection, _ session: Session) {
    self.connection = connection
    self.session = session
  }

  public func part(_ path: [String], query: [(String, [String])], from start: Int64) async throws -> FilePart {
    let part = try await connection.file(session, path, query: query, from: start)
    return FilePart(total: part.total, start: part.start, next: { try await part.body.next() }, cancel: { part.body.cancel() })
  }
}

/// What a photo is fetched as.
enum RemoteFile: Hashable, Sendable {
  case original(RemoteId, edited: Bool)
  case preview(RemoteId)

  var path: [String] {
    switch self {
    case let .original(id, _): ["assets", id.description, "original"]
    case let .preview(id): ["assets", id.description, "thumbnail"]
    }
  }

  var query: [(String, [String])] {
    switch self {
    case let .original(_, edited): [("edited", ["\(edited)"])]
    case .preview: [("size", ["preview"]), ("edited", ["true"])]
    }
  }
}

/// Fetches a file onto the disk. A connection that breaks is taken up where it broke, a few times.
struct FileFetcher: Sendable {
  let source: any FileSource
  var tries = 3
  /// Before each further try, in seconds.
  var pause = 1.0

  struct Short: Error {}

  /// `progress` is what has come and how much there is, if that is known.
  func fetch(_ file: RemoteFile, to url: URL, progress: @escaping @Sendable (Int64, Int64?) -> Void) async throws {
    guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
    let handle = try FileHandle(forWritingTo: url)
    defer { try? handle.close() }
    var written: Int64 = 0
    var left = tries
    while true {
      do {
        try await read(file, handle, &written, progress)
        return
      } catch {
        left -= 1
        guard left > 0, Self.isWorthAnother(error), !Task.isCancelled else { throw error }
        try await Task.sleep(for: .seconds(pause))
      }
    }
  }

  private static func isWorthAnother(_ error: any Error) -> Bool {
    switch error {
    case is Short, is URLError, AppError.unreachable: true
    default: false
    }
  }

  private func read(
    _ file: RemoteFile, _ handle: FileHandle, _ written: inout Int64, _ progress: @Sendable (Int64, Int64?) -> Void
  ) async throws {
    let part = try await source.part(file.path, query: file.query, from: written)
    if part.start != written {
      // It gives no parts: from the beginning again.
      guard part.start == 0 else { throw Short() }
      try handle.truncate(atOffset: 0)
      try handle.seek(toOffset: 0)
      written = 0
    }
    do {
      while let data = try await part.next() {
        try Task.checkCancellation()
        try handle.write(contentsOf: data)
        written += Int64(data.count)
        progress(written, part.total)
      }
    } catch {
      part.cancel()
      throw error
    }
    if let total = part.total, written != total { throw Short() }
  }
}
