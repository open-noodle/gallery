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

  public enum Hero {
    public static let height = 320.0, parallax = 0.35
  }

  public enum Memory {
    public static let photo = 5.0, videoShortest = 3.0, videoLongest = 15.0
  }
}
