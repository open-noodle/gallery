import SwiftUI

enum AppMode: String, CaseIterable {
  case normal, firstRun, empty, loading, offline, syncing
  var label: String { self == .firstRun ? "First run" : rawValue.capitalized }
}

enum Role: String, CaseIterable { case owner, editor, viewer }

enum LibraryLook: Int, CaseIterable {
  case shelves, mosaic, index, both
  var label: String { ["A Shelves", "B Mosaic", "C Index", "A + C"][rawValue] }
}

/// What the hidden panel switches. Kept across launches; launch arguments win for one run.
@Observable final class Proto {
  static let shared = Proto()
  @ObservationIgnored private let d = UserDefaults.standard
  private init() {}

  private(set) var tick = 0

  private func get(_ k: String, _ v: Int) -> Int {
    _ = tick
    return d.object(forKey: k) == nil ? v : d.integer(forKey: k)
  }

  private func set(_ k: String, _ v: Int) {
    d.set(v, forKey: k)
    tick += 1
  }

  private func flag(_ k: String, _ v: Bool = false) -> Bool { get(k, v ? 1 : 0) == 1 }

  func reset() {
    for k in ["big", "mode", "theme", "rtl", "reduced", "haptics", "readOnly", "look", "albumsInDock", "shown", "fps", "landing", "dates", "d12", "d6pinch", "d6days", "d6years"] {
      d.removeObject(forKey: k)
    }
    tick += 1
  }

  var big: Bool { get { flag("big") } set { set("big", newValue ? 1 : 0) } }
  var mode: AppMode {
    get {
      _ = tick
      return AppMode(rawValue: d.string(forKey: "mode") ?? "normal") ?? .normal
    }
    set {
      d.set(newValue.rawValue, forKey: "mode")
      tick += 1
    }
  }
  var theme: Int { get { get("theme", 0) } set { set("theme", newValue) } }
  var rtl: Bool { get { flag("rtl") } set { set("rtl", newValue ? 1 : 0) } }
  var reduced: Bool { get { flag("reduced") } set { set("reduced", newValue ? 1 : 0) } }
  var haptics: Bool { get { flag("haptics", true) } set { set("haptics", newValue ? 1 : 0) } }
  var readOnly: Bool { get { flag("readOnly") } set { set("readOnly", newValue ? 1 : 0) } }
  var look: LibraryLook { get { LibraryLook(rawValue: get("look", 0)) ?? .shelves } set { set("look", newValue.rawValue) } }
  var albumsInDock: Bool { get { flag("albumsInDock") } set { set("albumsInDock", newValue ? 1 : 0) } }
  var shown: Int { get { get("shown", 0) } set { set("shown", newValue) } } // everything, only mine, only spaces
  var fps: Bool { get { flag("fps") } set { set("fps", newValue ? 1 : 0) } }

  // Open decisions shared with Android.
  /// How All shows dates: headings as they were, labels on photos when dense, no headings at all.
  var dates: Int { get { get("dates", 2) } set { set("dates", newValue) } }
  /// Day blocks with headings, off unless asked for.
  var dayHeadings: Bool { get { dates != 2 } set { dates = newValue ? 1 : 2 } }
  var landing: Int { get { get("landing", 0) } set { set("landing", newValue) } } // energetic, between, soft
  var reducedKeepsFades: Bool { get { flag("d12", true) } set { set("d12", newValue ? 1 : 0) } }
  var pinchInForMore: Bool { get { flag("d6pinch", true) } set { set("d6pinch", newValue ? 1 : 0) } }
  var alwaysDays: Bool { get { flag("d6days") } set { set("d6days", newValue ? 1 : 0) } }
  var yearColumns: Int { get { get("d6years", 3) } set { set("d6years", newValue) } }
}
