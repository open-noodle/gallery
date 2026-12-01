import Foundation

/// Cleanup's remembered choices (39.2, 39.4), one JSON text. What is missing or cannot be read is its default.
public struct CleanupPrefs: Hashable, Sendable {
  public enum DeckMode: String, Sendable { case swipe, button }
  public enum View: String, Sendable { case swipe, grid }

  /// One for every deck.
  public var deckMode = DeckMode.swipe
  public private(set) var views: [CleanupQueue: View] = [:]
  private var changed: [CleanupQueue: CleanupFilters] = [:]
  /// Shown once each, seen as soon as they show.
  public var overlaySeen = false
  public var seriesOverlaySeen = false
  public var gridHintSeen = false

  public init() {}

  public func view(_ queue: CleanupQueue) -> View { views[queue] ?? .swipe }
  public mutating func set(_ view: View, _ queue: CleanupQueue) { views[queue] = view }
  public func filters(_ queue: CleanupQueue) -> CleanupFilters { changed[queue] ?? CleanupFilters(queue) }
  public mutating func set(_ filters: CleanupFilters) { if filters.queue.hasFilters { changed[filters.queue] = filters } }

  public init(saved: String?) {
    guard let json = saved.flatMap({ try? JSONSerialization.jsonObject(with: Data($0.utf8)) }) as? [String: Any] else { return }
    func flag(_ key: String) -> Bool { (json[key] as? NSNumber).map { $0 === kCFBooleanTrue } ?? false }
    deckMode = (json["deckMode"] as? String).flatMap(DeckMode.init) ?? .swipe
    overlaySeen = flag("overlaySeen")
    seriesOverlaySeen = flag("seriesOverlaySeen")
    gridHintSeen = flag("gridHintSeen")
    for (slug, name) in json["views"] as? [String: Any] ?? [:] {
      if let queue = CleanupQueue(rawValue: slug), let view = (name as? String).flatMap(View.init) { views[queue] = view }
    }
    for (slug, raw) in json["filters"] as? [String: Any] ?? [:] {
      guard let queue = CleanupQueue(rawValue: slug), queue.hasFilters else { continue }
      var filters = CleanupFilters(queue)
      let stored = raw as? [String: Any] ?? [:]
      if let known = (stored["strictness"] as? String).flatMap(CleanupStrictness.init) { filters.strictness = known }
      if let known = (stored["reason"] as? String).flatMap(CleanupBlurReason.init) { filters.reason = known }
      if let known = (stored["type"] as? String).flatMap(CleanupAssetType.init) { filters.type = known }
      if let flag = stored["hideFaces"] as? NSNumber, flag === kCFBooleanTrue || flag === kCFBooleanFalse {
        filters.hidesFaces = flag.boolValue
      }
      if let size = stored["minSize"] as? Int, size >= 0 { filters.minSize = size }
      changed[queue] = filters
    }
  }

  public var saved: String {
    let filters = changed.map { queue, f -> (String, [String: Any]) in
      (queue.rawValue, queue == .blurry
        ? ["strictness": f.strictness.rawValue, "reason": f.reason.rawValue, "hideFaces": f.hidesFaces]
        : ["type": f.type.rawValue, "minSize": f.minSize])
    }
    let json: [String: Any] = [
      "deckMode": deckMode.rawValue,
      "views": Dictionary(uniqueKeysWithValues: views.map { ($0.key.rawValue, $0.value.rawValue) }),
      "filters": Dictionary(uniqueKeysWithValues: filters), "overlaySeen": overlaySeen, "seriesOverlaySeen": seriesOverlaySeen,
      "gridHintSeen": gridHintSeen,
    ]
    return (try? JSONSerialization.data(withJSONObject: json, options: .sortedKeys)).map { String(decoding: $0, as: UTF8.self) }
      ?? ""
  }
}
