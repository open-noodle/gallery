import CoreModel

/// What a pin with a widget of its own draws at its size (#1425). A tile, strip or small pin is its cover, with its name (and,
/// but on a tile, its count) over it. A medium or large one is a mosaic of its page's first photos: medium one large photo and
/// up to four small beside it, large up to three by three. Fewer photos share the card (`WidgetTiles`), so no place is left
/// empty. Without photos (an empty album), before they are read, and without the server, it is its cover: the widget is a
/// cell of the grid, so its size never changes in between.
public enum PinContent: Equatable, Sendable {
  case cover
  /// How many of the first photos it shows.
  case mosaic(Int)

  /// How many photos the mosaic of `size` shows at most; none for the sizes that are a cover.
  public static func most(_ size: WidgetSize) -> Int {
    switch size {
    case .medium: 5
    case .large: 9
    default: 0
    }
  }

  /// `photos`: how many the page has, nil while they are read.
  public static func of(_ size: WidgetSize, photos: Int?, isOffline: Bool) -> PinContent {
    let most = most(size)
    guard most > 0, !isOffline, let photos, photos > 0 else { return .cover }
    return .mosaic(min(photos, most))
  }

  /// A tile is too small for a count under its name.
  public static func showsCount(_ size: WidgetSize) -> Bool { size != .tile }

  /// How many small photos stand beside the large one in a medium mosaic of `count`; with none, the large one fills it.
  public static func mediumBeside(_ count: Int) -> Int { max(0, min(count, most(.medium)) - 1) }
}
