import Foundation

/// What the `BackgroundUpload` extension saw the server accept, in a file of its own (`ShelfFolder.uploadProgressName`): the
/// shelf is the app's, and the two would write over each other.
public struct UploadProgress: Hashable, Sendable, Codable {
  /// Epoch milliseconds of each upload accepted, newest last.
  public var accepted: [Int64]
  public var lastAcceptedAt: Int64?

  /// Kept: more than a run uploads between two writes of the shelf.
  public static let most = 500

  public init(accepted: [Int64] = [], lastAcceptedAt: Int64? = nil) {
    self.accepted = accepted
    self.lastAcceptedAt = lastAcceptedAt
  }

  enum CodingKeys: String, CodingKey { case accepted, lastAcceptedAt }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    accepted = (try? box.decodeIfPresent([Int64].self, forKey: .accepted)) ?? []
    lastAcceptedAt = try? box.decodeIfPresent(Int64.self, forKey: .lastAcceptedAt)
  }
}

extension UploadProgress {
  /// In the widgets' folder of the app group (`ShelfFolder`), which the extension finds by the group's name.
  public static let folderName = "widgets"
  public static let fileName = "upload-progress.json"

  public static func decode(_ data: Data) -> UploadProgress? { try? JSONDecoder().decode(UploadProgress.self, from: data) }

  /// Adds one upload accepted at `at` to the file in `folder`, the newest `most` kept. The upload extension's own write.
  public static func note(_ at: Int64, in folder: URL) throws {
    let file = folder.appendingPathComponent(fileName)
    var progress = (try? Data(contentsOf: file)).flatMap(decode) ?? UploadProgress()
    progress.accepted.append(at)
    progress.accepted = Array(progress.accepted.suffix(most))
    progress.lastAcceptedAt = max(progress.lastAcceptedAt ?? at, at)
    try JSONEncoder().encode(progress).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }
}
