import CoreAPI
import Foundation

// Which file of a photo it is, what it is called and what is never uploaded. From the Flutter app's PHAssetExtensions.swift.

/// The kinds of files a photo is made of, by the names PhotoKit has for them.
public enum ResourceKind: String, CaseIterable, Sendable {
  case photo, video, audio, alternatePhoto, fullSizePhoto, fullSizeVideo, adjustmentData, adjustmentBasePhoto, pairedVideo
  case fullSizePairedVideo, adjustmentBasePairedVideo, adjustmentBaseVideo, photoProxy
  /// Of a newer system.
  case unknown
}

public struct ResourceFacts: Hashable, Sendable {
  public let kind: ResourceKind
  public let name: String
  /// Whether the library says it is what the photo is now. Nil when it does not tell.
  public let isCurrent: Bool?
  public let isRaw: Bool

  public init(kind: ResourceKind, name: String, isCurrent: Bool?, isRaw: Bool = false) {
    self.kind = kind
    self.name = name
    self.isCurrent = isCurrent
    self.isRaw = isRaw
  }
}

public enum Resources {
  /// Where in `resources` the file is that is hashed and uploaded. Nil when there is none.
  public static func current(_ resources: [ResourceFacts], _ type: DeviceAssetType) -> Int? {
    let kinds: Set<ResourceKind> = type == .image
      ? [.photo, .alternatePhoto, .fullSizePhoto] : [.video, .fullSizeVideo, .fullSizePairedVideo]
    let fullSize: ResourceKind = type == .image ? .fullSizePhoto : .fullSizeVideo
    let original: ResourceKind = type == .image ? .photo : .video
    let found = resources.indices.filter { kinds.contains(resources[$0].kind) }
    if found.count < 2 { return found.first }
    if let current = found.first(where: { resources[$0].isCurrent == true }) { return current }
    if let edited = found.first(where: { resources[$0].kind == fullSize }) { return edited }
    // Today's app gives up here: a photo of which nothing is said to be current, such as a RAW beside a JPEG.
    return found.first { resources[$0].kind == original }
  }

  /// The video of a Live Photo. The edited one of an edited photo, as its picture is.
  public static func pairedVideo(_ resources: [ResourceFacts]) -> Int? {
    resources.firstIndex { $0.kind == .fullSizePairedVideo } ?? resources.firstIndex { $0.kind == .pairedVideo }
  }

  /// What the photo has beside what is uploaded.
  public static func others(_ resources: [ResourceFacts], _ type: DeviceAssetType) -> OtherParts {
    guard let current = current(resources, type) else { return [] }
    var parts: OtherParts = []
    let kind = resources[current].kind
    if kind == .fullSizePhoto || kind == .fullSizeVideo || kind == .fullSizePairedVideo { parts.insert(.original) }
    if resources.indices.contains(where: { $0 != current && resources[$0].isRaw }) { parts.insert(.raw) }
    return parts
  }

  /// What the photo uploads with: the name it was taken or saved under, with the extension of the file that is sent, which an
  /// edit changes. `listed` is the library's own name for the photo, for files without a name or an extension.
  public static func name(_ resources: [ResourceFacts], _ type: DeviceAssetType, listed: String?) -> String? {
    guard let current = current(resources, type).map({ resources[$0].name }) else { return nil }
    let original = resources.first { $0.kind == (type == .image ? .photo : .video) }?.name ?? current
    let name = [original, current, listed ?? ""].first { !$0.isEmpty } ?? ""
    let end = [current, listed ?? ""].map(ending).first { !$0.isEmpty } ?? ""
    if end.isEmpty { return name }
    return String(name.dropLast(ending(name).count)) + end
  }

  private static func ending(_ name: String) -> Substring {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex, name.index(after: dot) != name.endIndex else { return "" }
    return name[dot...]
  }

  /// Lower case, with the dot. A leading dot does not start one.
  public static func `extension`(_ name: String) -> String {
    ending(name).lowercased()
  }
}

/// Milliseconds, rounded down, as the Flutter app rounds seconds down: the second that is compared with the server's is then
/// the same. A whole millisecond is not always whole in a double.
public func milliseconds(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000 + 0.001).rounded(.down)) }
