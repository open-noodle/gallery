import CoreModel
import Foundation

/// What the user pinned to the top of the Library, in their order. Stored as text, one page each, so
/// that one this version cannot read is left out and not the whole row. A pin of something that is gone is kept and not shown:
/// it may come back. As Android's `Pins`.
public enum Pins {
  /// Before the user changed anything.
  public static let standard: [Route] = [.photoList(.favorites)]

  /// A row of more is not looked through any more.
  public static let most = 12

  public static func read(_ saved: [String]?) -> [Route] {
    guard let saved else { return standard }
    var out: [Route] = []
    for text in saved {
      guard let route = decode(text), isPinnable(route), !out.contains(route) else { continue }
      out.append(route)
      if out.count == most { break }
    }
    return out
  }

  public static func write(_ pins: [Route]) -> [String] { pins.compactMap(encode) }

  /// `pins` written over `saved`, `libraryPins` as it was: each pin as the text it was stored as (`texts`), a new one as this
  /// app writes it. A text this app cannot read (another version's) stays, after the pin it followed; one that followed a pin
  /// now gone, after the pin before that; one before every pin, first.
  public static func write(_ pins: [Route], over saved: [String], texts: [Route: String]) -> [String] {
    let kept = Set(pins)
    var leading: [String] = [], after: [Route: [String]] = [:], last: Route?
    for text in saved {
      if let route = decode(text), isPinnable(route) {
        if kept.contains(route) { last = route }
      } else if let last {
        after[last, default: []].append(text)
      } else {
        leading.append(text)
      }
    }
    return leading + pins.flatMap { route in [texts[route] ?? encode(route)].compactMap { $0 } + (after[route] ?? []) }
  }

  /// The text each pin `saved` holds was stored as, the first where one is there twice.
  public static func texts(_ saved: [String]) -> [Route: String] {
    var out: [Route: String] = [:]
    for text in saved {
      if let route = decode(text), out[route] == nil { out[route] = text }
    }
    return out
  }

  /// Pages that are worth a place there: collections of photos, not settings or a single photo.
  public static func isPinnable(_ route: Route) -> Bool {
    switch route {
    case .photoList, .deviceAlbum, .partner, .album, .space, .person, .spacePerson: true
    default: false
    }
  }

  /// At the end. Nothing changes for one that is there already, or when the row is full.
  public static func add(_ pins: [Route], _ route: Route) -> [Route] {
    pins.contains(route) || pins.count >= most || !isPinnable(route) ? pins : pins + [route]
  }

  public static func remove(_ pins: [Route], _ route: Route) -> [Route] { pins.filter { $0 != route } }

  /// `by` places later, or earlier when negative, as far as the row goes.
  public static func move(_ pins: [Route], _ route: Route, by: Int) -> [Route] {
    guard let from = pins.firstIndex(of: route) else { return pins }
    let to = min(max(from + by, 0), pins.count - 1)
    guard to != from else { return pins }
    var out = pins
    out.insert(out.remove(at: from), at: to)
    return out
  }

  /// Moves one of those shown (`shown`, a part of `pins` in the same order) one place among them; the hidden keep their places.
  public static func step(_ pins: [Route], shown: [Route], _ route: Route, toward: Int) -> [Route] {
    guard let at = shown.firstIndex(of: route), shown.indices.contains(at + toward),
      let neighbor = pins.firstIndex(of: shown[at + toward]), let from = pins.firstIndex(of: route)
    else { return pins }
    return move(pins, route, by: neighbor - from)
  }

  private static func decode(_ text: String) -> Route? { try? JSONDecoder().decode(Route.self, from: Data(text.utf8)) }

  private static func encode(_ route: Route) -> String? {
    let coder = JSONEncoder()
    coder.outputFormatting = .sortedKeys
    return (try? coder.encode(route)).flatMap { String(data: $0, encoding: .utf8) }
  }
}
