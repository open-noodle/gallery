import CoreGraphics
import UIMotion

/// A page's grid in points and how its edit mode feels, passed by the page (#1425): the engine draws and measures with these
/// and names no page's numbers. `cell` and `gap` are the page's own; `feel` is edit mode's timing and reach.
public struct GridMetrics: Hashable, Sendable {
  /// A cell's height, and the gap between cells.
  public var cell: CGFloat
  public var gap: CGFloat
  public var feel: Feel

  public init(cell: CGFloat, gap: CGFloat, feel: Feel) {
    self.cell = cell
    self.gap = gap
    self.feel = feel
  }

  /// Edit mode's numbers: the jiggle, the hold that lifts, the lifted copy, the gap's chooser, autoscroll, the handle, the −
  /// and the size label.
  public struct Feel: Hashable, Sendable {
    /// Degrees either way, each way in `jiggleTime` seconds.
    public var jiggle: Double
    public var jiggleTime: Double
    /// A hold this long that moves less than `slop` points lifts a widget.
    public var hold: Double
    public var slop: Double
    /// The lifted copy: this much larger, tilted this many degrees.
    public var lift: Double
    public var liftTilt: Double
    /// The gap moves once another place is `gapLead` points nearer for `gapDelay` seconds.
    public var gapLead: Double
    public var gapDelay: Double
    /// Autoscroll within `edgeZone` points of the edge, up to `edgeSpeed` points a second.
    public var edgeZone: Double
    public var edgeSpeed: Double
    /// A handle within `rightEdge` points of the grid's right edge reaches every column; the current size is favoured by
    /// `sizeBias` of a cell.
    public var rightEdge: Double
    public var sizeBias: Double
    /// The − and the handle: drawn `badge` wide, taking touches `badgeTouch` wide; a handle reaches `handleReach` further in.
    public var badge: CGFloat
    public var badgeTouch: CGFloat
    public var handleReach: CGFloat
    /// The size label's distance from the bottom of the safe area.
    public var labelBottom: CGFloat

    public init(
      jiggle: Double, jiggleTime: Double, hold: Double, slop: Double, lift: Double, liftTilt: Double, gapLead: Double,
      gapDelay: Double, edgeZone: Double, edgeSpeed: Double, rightEdge: Double, sizeBias: Double, badge: CGFloat,
      badgeTouch: CGFloat, handleReach: CGFloat, labelBottom: CGFloat
    ) {
      self.jiggle = jiggle
      self.jiggleTime = jiggleTime
      self.hold = hold
      self.slop = slop
      self.lift = lift
      self.liftTilt = liftTilt
      self.gapLead = gapLead
      self.gapDelay = gapDelay
      self.edgeZone = edgeZone
      self.edgeSpeed = edgeSpeed
      self.rightEdge = rightEdge
      self.sizeBias = sizeBias
      self.badge = badge
      self.badgeTouch = badgeTouch
      self.handleReach = handleReach
      self.labelBottom = labelBottom
    }

    /// The approved feel (`Approved.Search`), the Filters page's since it had an edit mode: what a page passes unless it
    /// has reason to feel otherwise.
    public static let approved = Feel(
      jiggle: Approved.Search.jiggle, jiggleTime: Approved.Search.jiggleTime, hold: Approved.Search.hold,
      slop: Approved.Search.slop, lift: Approved.Search.lift, liftTilt: Approved.Search.liftTilt, gapLead: Approved.Search.gapLead,
      gapDelay: Approved.Search.gapDelay, edgeZone: Approved.Search.edgeZone, edgeSpeed: Approved.Search.edgeSpeed,
      rightEdge: Approved.Search.rightEdge, sizeBias: Approved.Search.sizeBias, badge: Approved.Search.badge,
      badgeTouch: Approved.Search.badgeTouch, handleReach: Approved.Search.handleReach, labelBottom: Approved.Search.bottom + 26)
  }
}
