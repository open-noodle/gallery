import CoreModel

/// The Tags page's calls. Tags are not synced to the phone, so the last answers are kept for when the server cannot be asked.
public protocol TagsPort: Sendable {
  /// The last list; nil where none was read.
  func kept() async -> TagList?
  func read() async throws -> TagList
  /// The photos of a tag and of the tags under it, as last read.
  func keptPhotos(_ tag: String) async -> [RemoteId]?
  func photos(_ tag: String, ids: [RemoteId]) async throws -> [RemoteId]
}
