import CoreAPI
import CoreModel
import Foundation

/// Pictures of faces on the disk, beside the account's other pictures, so that a people page shows them at once at its next
/// opening too. A new face changes `version` (the person's `updatedAt`) and so the file; old ones go when room is needed. The
/// folder is one account's and is removed with the account's other pictures when its session ends.
public final class KeptFaces: FacePictures {
  /// Some thousands of faces.
  public static let limit = 64 << 20

  private let source: any FacePictures
  private let disk: DiskCache

  public init(_ folder: URL, _ source: any FacePictures, limit: Int = KeptFaces.limit) {
    self.source = source
    disk = DiskCache(folder, limit: limit)
  }

  init(_ source: any FacePictures, _ disk: DiskCache) {
    self.source = source
    self.disk = disk
  }

  static func key(_ ref: PersonRef, _ version: String?) -> String {
    "\(ref.space?.description ?? "-")/\(ref.id)/\(version ?? "")"
  }

  public func picture(of ref: PersonRef, version: String?) async -> Data? {
    let key = Self.key(ref, version)
    if let data = disk.get(key) { return data }
    guard let data = await source.picture(of: ref, version: version) else { return nil }
    disk.put(key, data)
    return data
  }

  public func clear() { disk.clear() }
}
