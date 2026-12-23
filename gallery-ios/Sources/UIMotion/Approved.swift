/// Numbers the owner approved on a device that are neither a spring nor a time of the grid: the prototype's, for the slices
/// that build these screens.
public enum Approved {
  public enum Viewer {
    /// Pulled down this far of the height, or this fast in points per second, it closes.
    public static let closeAt = 0.12, closeSpeed = 900.0
    /// Pulled up this far of the panel, or this fast, it shows the details.
    public static let detailsAt = 0.35, detailsSpeed = 600.0
    /// The panel's share of the height in portrait.
    public static let panel = 0.56
    public static let zoom = 5.0, doubleTap = 2.5
  }

  public enum Toast {
    public static let seconds = 2.5, withUndo = 5.0
  }

  public enum Selection {
    /// The bar that stands where the tab bar was.
    public static let bar = 62.0, barWidth = 560.0, symbol = 20.0, label = 10.0
    /// A button of it while a finger is on it.
    public static let press = 0.86
    /// Photos fly to this far above a button's middle, over its symbol.
    public static let aim = 8.0
    /// What is ready sooner shows no progress.
    public static let patience = 0.35
    /// How long a photo that the server took may stay in the list, until it is shown again.
    public static let leaving = 3.0
  }

  public enum Shell {
    /// Below the top safe area: where photos begin, where cards do, and how far the title's fade reaches.
    public static let head = 78.0, overviewHead = 88.0, scrim = 92.0
    /// Above the bar.
    public static let foot = 20.0
    /// The grouping pill of a tablet, as wide as the bar below it, and the room it takes.
    public static let pillWidth = 412.0, pillHeight = 48.0, pill = 56.0
    public static let avatar = 38.0
    /// A sync that is done sooner is not shown.
    public static let syncPatience = 0.4
    public static let toastBottom = 128.0
    /// While searching, toasts clear the field and the bar above it.
    public static let toastSearch = 146.0
  }

  /// Search where you are.
  public enum Search {
    /// The grid while the answer for what is asked now is still to come.
    public static let dimmed = 0.45
    /// The field and ✕, as high as the system's glass buttons, and the room above them for the quick filter bar.
    public static let field = 48.0, quickBar = 52.0
    /// From the bottom of the screen's safe area.
    public static let bottom = 8.0
    /// The field's placeholder and magnifying glass are the label colour at this strength: the system's grey on plain glass
    /// was hard to read over the photos. The field's glass is the same as every other glass beside it (issue 1423).
    public static let placeholderInk = 0.72
    /// Our magnifying glass grows with the text up to this size, which the field's height holds (B16).
    public static let glassMost = 26.0
    /// A list's room under its last row while its search is open, for the field at the bottom.
    public static let listRoom = 72.0
    /// The typing panel stops this far below the top of the screen's safe area, under the count.
    public static let panelTop = 56.0
    /// The scope control's name is cut short beyond this width, so that the field keeps room for what is typed.
    public static let scopeWidth = 150.0
    /// The Filters page's grid: a cell's height at the standard text size and the gap between cells.
    public static let cell = 57.0, gap = 9.0

    // Edit mode.
    /// Widgets jiggle this many degrees either way, each way in this many seconds, neighbours out of phase.
    public static let jiggle = 1.1, jiggleTime = 0.26
    /// A widget lifts after a hold this long that moves less than `slop` points; more than that first scrolls. A touch that
    /// moves less than `slop` is a tap.
    public static let hold = 0.15, slop = 10.0
    /// The lifted copy: this much larger, tilted this many degrees.
    public static let lift = 1.06, liftTilt = -1.5
    /// The gap moves once another place is this many points nearer and has stayed nearest this many seconds.
    public static let gapLead = 16.0, gapDelay = 0.1
    /// Within this many points of the scroll area's top or bottom the page scrolls, up to this many points a second.
    public static let edgeZone = 60.0, edgeSpeed = 600.0
    /// A resize handle within this many points of the grid's right edge reaches every column; the current size is favoured
    /// by this much of a cell.
    public static let rightEdge = 24.0, sizeBias = 0.45
    /// The − and the handle are drawn this big, and take touches this big.
    public static let badge = 22.0, badgeTouch = 44.0
    /// A handle takes touches up to this many points further in, towards the middle of the widget it sizes (#1425): 60
    /// points square on a widget large enough, never further out than its 44 and never where a − is.
    public static let handleReach = 16.0
  }

  public enum Hero {
    public static let height = 320.0, parallax = 0.35
  }

  public enum Memory {
    public static let photo = 5.0, videoShortest = 3.0, videoLongest = 15.0
  }
}
