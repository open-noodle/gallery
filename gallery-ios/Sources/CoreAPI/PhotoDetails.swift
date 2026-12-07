import CoreModel
import Foundation

/// What the server says of one photo beyond what was synced: its tags, and whether this viewer may change it.
public struct ServerPhotoDetails: Sendable {
  public var description: String?
  public var rating: Int?
  public var tags: [PhotoTag]
  /// The server's own answer where it has one (Gallery); nil on stock Immich.
  public var canEdit: Bool?
  public var owner: RemoteId?

  public init(description: String? = nil, rating: Int? = nil, tags: [PhotoTag] = [], canEdit: Bool? = nil, owner: RemoteId? = nil) {
    self.description = description
    self.rating = rating
    self.tags = tags
    self.canEdit = canEdit
    self.owner = owner
  }
}

/// An album a photo is in.
public struct AlbumMention: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public let name: String
  public let count: Int?
  public init(id: RemoteId, name: String, count: Int? = nil) {
    self.id = id
    self.name = name
    self.count = count
  }
}

/// A space a photo is in, by any path: added to it, in an album linked to it, or in a library linked to it.
public struct SpaceMention: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public let name: String
  public init(id: RemoteId, name: String) {
    self.id = id
    self.name = name
  }
}

/// Changes of a photo's facts (23). Each waits for the server; nothing is queued while it cannot be asked (4.12).
public protocol PhotoFactsServer: Sendable {
  func details(_ asset: RemoteId) async throws -> ServerPhotoDetails
  func setDescription(_ asset: RemoteId, _ text: String) async throws
  /// Nil clears it.
  func setRating(_ asset: RemoteId, _ stars: Int?) async throws
  /// Of several at once, from a selection.
  func setTakenAt(_ assets: [RemoteId], _ at: TakenAt) async throws
  func tags() async throws -> [PhotoTag]
  /// Those that exist are returned as they are.
  func createTags(_ values: [String]) async throws -> [PhotoTag]
  /// How many photos got them.
  func tag(_ assets: [RemoteId], with tags: [RemoteId]) async throws -> Int
  func untag(_ assets: [RemoteId], _ tag: RemoteId) async throws -> Int
  func albums(with asset: RemoteId) async throws -> [AlbumMention]
}

/// The text the server read in photos, as it was synced.
public protocol RecognizedTexts: Sendable {
  func text(in asset: RemoteId) async throws -> [RecognizedText]
}

/// What is known of a row here and on the server, for the troubleshooting page.
public protocol TroubleshootSource: Sendable {
  func facts(_ ref: AssetRef) async throws -> TroubleshootFacts
}
