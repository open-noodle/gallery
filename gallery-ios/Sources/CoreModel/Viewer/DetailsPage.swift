/// The page of a picture and its details, which scrolls as one piece: the picture in the middle of the window, its details
/// right below it. In points. The numbers are the Flutter app's (`asset_page.widget.dart`, `scroll_extensions.dart`);
/// `fixtures/details_page` holds both native apps to them.
public struct DetailsPage: Equatable, Sendable {
  public let window: Double
  /// The picture's height as it fits the window.
  public let picture: Double

  public init(window: Double, picture: Double) {
    self.window = window
    self.picture = picture
  }

  /// The details lie over this much of the picture's lower edge, so that no black shows in their round corners.
  public static let overlap = 24.0
  private static let leastStop = 60.0, fast = 700.0, near = 30.0
  /// So much of the details is in the window at first, and they are fully there after this part of the way.
  private static let peek = 60.0, faded = 0.75

  /// Where the details begin on the page.
  public var begin: Double { (window + picture) / 2 - Self.overlap }

  /// How far the page is scrolled where it rests with its details open: they begin a third of the way down the window.
  public var stop: Double { max(begin - window / 3, Self.leastStop) }

  /// The least height of the details, so that the page can be scrolled to `stop`.
  public var least: Double { window - begin + stop }

  /// Where the page comes to rest when it is let go at `at` with `speed`, a second, above 0 further into the details: 0 the
  /// picture, or `stop`. Nil: it goes on like any list, which would come to rest at `end`.
  public func rest(at: Double, speed: Double, end: Double) -> Double? {
    if isOpen(at), isOpen(end) { return nil }
    if speed > Self.fast { return stop }
    if speed < -Self.fast { return isOpen(at) ? stop : 0 }
    return at < Self.near ? 0 : stop
  }

  /// On their way in the details are so far below their place at the picture: they come from near the lower edge of the window, faster than
  /// the picture moves up, and have caught up with it at the stop. They slow down to its speed, and don't bump into it.
  public func lag(at: Double) -> Double {
    let left = 1 - way(at)
    return max(0, window - Self.peek - begin) * left * left
  }

  /// How much they have faded in, from 0 to 1.
  public func shown(at: Double) -> Double {
    let part = min(1, way(at) / Self.faded)
    return part * part * (3 - 2 * part)
  }

  private func way(_ at: Double) -> Double { min(1, max(0, at / stop)) }

  /// At its stop or further. A position is whole pixels, so it may be a little less than the stop itself.
  public func isOpen(_ at: Double) -> Bool { at > stop - 1 }
}
