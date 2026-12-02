/// Numbers the owner approved on a device that are neither a spring nor a time of the grid: the prototype's, for the slices
/// that build these screens (spec 5).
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

  public enum Hero {
    public static let height = 320.0, parallax = 0.35
  }

  public enum Memory {
    public static let photo = 5.0, videoShortest = 3.0, videoLongest = 15.0
  }
}
