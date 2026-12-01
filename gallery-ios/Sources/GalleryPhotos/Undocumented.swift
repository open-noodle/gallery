import Foundation
import Photos

/// What PhotoKit does not offer in its headers and the Flutter app, which is in the store, reads by key (spec finding 11). A key
/// the system does not know any more is not asked for, because asking would end the app; what is public takes its place.
enum Undocumented {
  /// "IMG_0001.HEIC", what the library itself calls the photo. Nil when the system does not tell.
  static func name(of asset: PHAsset) -> String? { text(asset, "filename") }

  /// Whether the file is what the photo is now.
  static func isCurrent(_ resource: PHAssetResource) -> Bool? { number(resource, "isCurrent")?.boolValue }

  private static func text(_ object: NSObject, _ key: String) -> String? {
    guard let text = value(object, key) as? String, !text.isEmpty else { return nil }
    return text
  }

  private static func number(_ object: NSObject, _ key: String) -> NSNumber? { value(object, key) as? NSNumber }

  private static func value(_ object: NSObject, _ key: String) -> Any? {
    object.responds(to: NSSelectorFromString(key)) ? object.value(forKey: key) : nil
  }
}
