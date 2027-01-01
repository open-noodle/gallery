import CoreAPI
import CoreModel
import Foundation
import UITimeline

/// When the controls show. What the user chose outlives zooming, details and pulling.
struct ViewerControls: Equatable {
  /// What the user last chose.
  private(set) var wanted = true
  /// Larger or smaller than it fits.
  var zoomed = false
  /// How far the details are up, 0 to 1.
  var details = 0.0
  /// A finger pulls the photo, or it flies home.
  var away = false
  /// VoiceOver or Switch Control: what cannot be seen cannot be reached.
  var assisted = false

  /// From here on the details are over them.
  static let under = 0.4

  var visible: Bool { !away && details < Self.under && (assisted || (wanted && !zoomed)) }

  /// Videos open with their controls hidden.
  mutating func opened(video: Bool) { if video { wanted = false } }

  /// What was not asked for by a tap: controls over a video that plays, after a while.
  mutating func timedOut(playing: Bool) { if playing && !assisted { wanted = false } }

  mutating func show(_ on: Bool) { wanted = on }

  enum Tap: Equatable { case nothing, toggled, closeDetails, next, previous }

  /// A tap at `x` of `width`. With tap to navigate, the outer quarters turn the page.
  mutating func tap(x: Double, width: Double, navigates: Bool, rtl: Bool) -> Tap {
    if details > 0.5 { return .closeDetails }
    if zoomed { return .nothing }
    if navigates {
      if x < width / 4 { return rtl ? .next : .previous }
      if x > width * 3 / 4 { return rtl ? .previous : .next }
    }
    wanted.toggle()
    return .toggled
  }
}

/// Back, one step at a time: zoom, details, viewer.
enum BackStep: Equatable {
  case unzoom, closeDetails, close

  static func next(zoomed: Bool, details: Bool) -> BackStep { zoomed ? .unzoom : details ? .closeDetails : .close }
}

/// Where the viewer stands after the list changed.
enum Follow: Equatable {
  /// The same photo, wherever it is now.
  case stay(Int)
  /// Its photo went; this one took its place.
  case turn(RowKey)
  /// Nothing is left.
  case close

  /// How far it looks for a neighbor that is still there.
  static let reach = 400

  /// `shown`: the photo of its stack that is shown instead. The stack may be listed by that one now.
  static func after(_ key: RowKey, _ old: TimelineIndex, _ new: TimelineIndex, shown: RowKey? = nil) -> Follow {
    if let i = new.find(key) { return .stay(i) }
    if let shown, new.find(shown) != nil { return .turn(shown) }
    guard new.size > 0 else { return .close }
    guard let at = old.find(key) else { return .turn(new.key(0)) }
    for k in at..<min(old.size, at + reach) { if new.find(old.key(k)) != nil { return .turn(old.key(k)) } }
    for k in stride(from: at - 1, through: max(0, at - reach), by: -1) {
      if new.find(old.key(k)) != nil { return .turn(old.key(k)) }
    }
    return .turn(new.key(min(at, new.size - 1)))
  }
}

/// The photo open in the viewer, to be open again after the app was gone.
public struct ViewerPlace: Hashable, Codable, Sendable {
  public var key: RowKey
  public var details: Bool
  public init(key: RowKey, details: Bool = false) {
    self.key = key
    self.details = details
  }
}
