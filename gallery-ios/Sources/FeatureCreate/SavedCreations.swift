import CoreModel
import CryptoKit
import Foundation

/// Saved creations the server was not told of yet: their file may go up hours later, long after the page is gone. They are
/// remembered with the file's checksum, by which the server finds the photo whoever uploaded it and whenever. Until then they are
/// not suggested again. One of these for the account, in a file that is cleared with it.
@MainActor
public final class SavedCreations {
  struct Entry: Hashable {
    let creation: RemoteId
    /// What the photo is stacked with: a creation of one photo only.
    let original: RemoteId?
    let checksum: Data
    let at: Date

    init(_ creation: Creation, _ file: Data, at: Date) {
      self.creation = creation.id
      original = creation.picture.photos.count == 1 ? creation.picture.photos[0].id : nil
      checksum = Data(Insecure.SHA1.hash(data: file))
      self.at = at
    }

    /// "creation original checksum time", with "-" for no original.
    init?(_ line: Substring) {
      let parts = line.split(separator: " ")
      guard parts.count == 4, let creation = RemoteId(String(parts[0])), let checksum = Data(base64Encoded: String(parts[2])),
        checksum.count == Insecure.SHA1.byteCount, let at = Double(parts[3])
      else { return nil }
      self.creation = creation
      original = RemoteId(String(parts[1]))
      self.checksum = checksum
      self.at = Date(timeIntervalSince1970: at)
    }

    var line: String { "\(creation) \(original?.description ?? "-") \(checksum.base64EncodedString()) \(Int(at.timeIntervalSince1970))" }
  }

  /// An upload that did not go up in this time is not going to: it may be suggested again.
  static let kept: TimeInterval = 30 * 86400
  private let file: URL

  public init(_ file: URL) { self.file = file }

  private(set) var entries: [Entry] {
    get { ((try? String(contentsOf: file, encoding: .utf8)) ?? "").split(separator: "\n").compactMap(Entry.init) }
    set {
      guard !newValue.isEmpty else {
        try? FileManager.default.removeItem(at: file)
        return
      }
      try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      try? Data(newValue.map(\.line).joined(separator: "\n").utf8).write(to: file, options: .atomic)
    }
  }

  var ids: Set<RemoteId> { Set(entries.map(\.creation)) }

  func add(_ entry: Entry) { entries = entries.filter { $0.creation != entry.creation } + [entry] }

  /// Those of before, as far as their files went up since.
  func settle(_ ports: CreationPorts, now: Date) async {
    entries = entries.filter { now.timeIntervalSince($0.at) < Self.kept }
    for entry in entries {
      // Nothing more is to be learnt of a server that is away.
      do { _ = try await settle(entry, ports) } catch { return }
    }
  }

  /// Nil while the server does not have the photo. What it could not be told now stays for the next time; what it refuses does not.
  func settle(_ entry: Entry, _ ports: CreationPorts) async throws -> (photo: RemoteId, isStacked: Bool)? {
    guard let photo = try await ports.server.photo(of: entry.checksum) else { return nil }
    do {
      _ = try await Self.unlessRefused { try await ports.server.saved(entry.creation, as: photo) }
      var isStacked = false
      if let original = entry.original { isStacked = try await Self.unlessRefused { try await ports.stack(original, photo) } }
      entries = entries.filter { $0.creation != entry.creation }
      return (photo, isStacked)
    } catch {
      return (photo, false)
    }
  }

  /// False when the server said no, which it will say again.
  private static func unlessRefused(_ call: () async throws -> Void) async throws -> Bool {
    do {
      try await call()
      return true
    } catch let error as AppError {
      switch error {
      case .gone, .forbidden, .unsupported, .validation: return false
      default: throw error
      }
    }
  }
}
