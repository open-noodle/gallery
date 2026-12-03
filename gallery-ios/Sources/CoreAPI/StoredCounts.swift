/// What this device has stored, as the sync status page counts it (29.2): every row, as the Flutter app counts its tables.
public struct StoredCounts: Hashable, Sendable {
  public var devicePhotos = 0
  public var serverPhotos = 0
  public var deviceAlbums = 0
  public var serverAlbums = 0
  public var memories = 0
  /// Device photos with a checksum.
  public var hashed = 0

  public init() {}
}
