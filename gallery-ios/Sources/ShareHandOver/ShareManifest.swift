import CoreModel
import Foundation

/// What a hand-over may hold (31.1). The extension refuses beyond them, and the app trusts nothing beyond them either: the
/// group container is written by another process, so a manifest is read as from a stranger.
public enum ShareLimits {
  /// The share sheet offers no more (`NSExtensionActivationRule`).
  public static let items = 100
  public static let manifestBytes = 256 * 1024
  public static let fileBytes: Int64 = 64 << 30
  public static let totalBytes: Int64 = 64 << 30
  /// What a copy leaves free on the device, so that the photo library, the app and the system go on working.
  public static let keepFree: Int64 = 1 << 30
  public static let nameBytes = 255
  /// The fields of a form before its file.
  public static let headBytes: Int64 = 8 * 1024
}

/// One photo or video, kept as the whole form `POST /assets` takes: what the app or the system sends is what was copied, and
/// no second copy is made for sending.
public struct ShareItem: Codable, Hashable, Sendable {
  public enum Kind: String, Codable, Sendable { case image, video }

  /// The file's name in the share's folder: digits only.
  public let file: String
  /// The original's name, which the server keeps.
  public let name: String
  public let kind: Kind
  /// Of the photo or video alone.
  public let size: Int64
  /// Where it begins in the form.
  public let offset: Int64
  /// Of the photo or video alone, lower-case hex.
  public let sha1: String
  /// The moving part of a Live Photo. The server pairs it with its photo by the id both carry, and hides it.
  public let isPairedVideo: Bool

  public init(file: String, name: String, kind: Kind, size: Int64, offset: Int64, sha1: String, isPairedVideo: Bool = false) {
    self.file = file
    self.name = name
    self.kind = kind
    self.size = size
    self.offset = offset
    self.sha1 = sha1
    self.isPairedVideo = isPairedVideo
  }

  /// The form's length on the disk.
  public func formLength(_ boundary: String) -> Int64 { offset + size + Int64(ShareForm.tail(boundary).count) }
}

/// The last file of a hand-over, written once everything else is on the disk. Without it the folder is a copy that never
/// ended, and nobody sends anything of it.
public struct ShareManifest: Codable, Hashable, Sendable {
  public static let currentFormat = 1
  public static let fileName = "manifest.json"

  public let format: Int
  public let id: String
  /// Whose it is: another account's is never sent.
  public let account: AccountKey
  /// Epoch milliseconds.
  public let createdAt: Int64
  public let boundary: String
  /// The extension handed the forms to the system's background session; the app sends only what the system did not.
  public let isSent: Bool
  public let items: [ShareItem]

  public init(id: String, account: AccountKey, createdAt: Int64, boundary: String, isSent: Bool, items: [ShareItem]) {
    format = Self.currentFormat
    self.id = id
    self.account = account
    self.createdAt = createdAt
    self.boundary = boundary
    self.isSent = isSent
    self.items = items
  }

  public var contentType: String { ShareForm.contentType(boundary) }

  public enum Refusal: Error, Equatable, Sendable {
    case tooLarge, unreadable, format, id, boundary, count, item(Int), total, pair
  }

  /// Everything the app relies on is checked here; a manifest that breaks any rule is no hand-over.
  public static func read(_ data: Data) throws -> ShareManifest {
    guard data.count <= ShareLimits.manifestBytes else { throw Refusal.tooLarge }
    guard isShallowJSON(data), let manifest = try? JSONDecoder().decode(ShareManifest.self, from: data) else {
      throw Refusal.unreadable
    }
    try manifest.check()
    return manifest
  }

  public func check() throws {
    guard format == Self.currentFormat else { throw Refusal.format }
    guard UUID(uuidString: id)?.uuidString == id else { throw Refusal.id }
    guard ShareForm.isBoundary(boundary) else { throw Refusal.boundary }
    guard (1...ShareLimits.items).contains(items.count) else { throw Refusal.count }
    var files = Set<String>(), total: Int64 = 0
    for (i, item) in items.enumerated() {
      guard item.file.wholeMatch(of: /[0-9]{1,3}/) != nil, files.insert(item.file).inserted,
            Self.isName(item.name), (0...ShareLimits.fileBytes).contains(item.size),
            (1...ShareLimits.headBytes).contains(item.offset), item.sha1.wholeMatch(of: /[0-9a-f]{40}/) != nil,
            !item.isPairedVideo || item.kind == .video
      else { throw Refusal.item(i) }
      total += item.size
    }
    guard total <= ShareLimits.totalBytes else { throw Refusal.total }
    // A moving part alone would be a hidden asset nobody sees.
    let videos = items.filter(\.isPairedVideo).count, photos = items.filter { $0.kind == .image }.count
    guard videos <= photos else { throw Refusal.pair }
  }

  /// A name the server and a file system take: no path, no control characters, not too long.
  public static func isName(_ name: String) -> Bool {
    !name.isEmpty && name.utf8.count <= ShareLimits.nameBytes && name != "." && name != ".."
      && !name.unicodeScalars.contains { $0 == "/" || $0 == "\\" || $0.properties.generalCategory == .control }
  }

  /// What `isName` takes, made of whatever another app called its file.
  public static func cleanName(_ name: String, fallback: String) -> String {
    var clean = String(String.UnicodeScalarView(name.unicodeScalars.map {
      $0 == "/" || $0 == "\\" || $0.properties.generalCategory == .control ? "_" : $0
    })).trimmingCharacters(in: .whitespaces)
    // Shortened before its extension, which says what the file is.
    let dot = clean.lastIndex(of: ".").map { clean.distance(from: clean.startIndex, to: $0) } ?? clean.count
    var cut = dot
    while clean.utf8.count > ShareLimits.nameBytes, cut > 0 {
      clean.remove(at: clean.index(clean.startIndex, offsetBy: cut - 1))
      cut -= 1
    }
    return isName(clean) ? clean : fallback
  }
}
