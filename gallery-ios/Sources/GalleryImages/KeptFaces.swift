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
  /// False once the session whose faces they are has ended: what arrives after its end is not kept.
  private let keeps: @Sendable () -> Bool

  public init(_ folder: URL, _ source: any FacePictures, limit: Int = KeptFaces.limit, keeps: @escaping @Sendable () -> Bool = { true }) {
    self.source = source
    disk = DiskCache(folder, limit: limit)
    self.keeps = keeps
  }

  init(_ source: any FacePictures, _ disk: DiskCache, keeps: @escaping @Sendable () -> Bool = { true }) {
    self.source = source
    self.disk = disk
    self.keeps = keeps
  }

  static func key(_ ref: PersonRef, _ version: String?) -> String {
    "\(ref.space?.description ?? "-")/\(ref.id)/\(version ?? "")"
  }

  public func picture(of ref: PersonRef, version: String?) async -> Data? {
    let key = Self.key(ref, version)
    if let data = disk.get(key) { return data }
    guard let data = await source.picture(of: ref, version: version), keeps() else { return nil }
    disk.put(key, data)
    return data
  }

  /// Not kept: they are looked at once, to choose one.
  public func picture(ofFace face: RemoteId, of ref: PersonRef) async -> Data? { await source.picture(ofFace: face, of: ref) }

  public func keep(_ data: Data, of ref: PersonRef, version: String?) {
    guard keeps() else { return }
    // Search asks for a face without a version, and would have the old one for as long as it is on the disk.
    for version in Set([version, nil]) { disk.put(Self.key(ref, version), data) }
  }

  public func clear() { disk.clear() }
}
