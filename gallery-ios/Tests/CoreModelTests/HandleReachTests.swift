import CoreModel
import Testing

/// A resize handle's touch area beyond its 44-point square (#1425): further in, never further out, never on a −. The widget
/// is at the origin, its handle's centre 5 points inside its bottom-right corner; the phone's 9-point gap.
struct HandleReachTests {
  typealias Box = HandleReach.Box

  private func more(_ w: Double, _ h: Double) -> Box? {
    HandleReach.more(
      square: Box(minX: w - 27, minY: h - 27, maxX: w + 17, maxY: h + 17), widget: Box(minX: 0, minY: 0, maxX: w, maxY: h),
      reach: 16, badge: 44, inside: 5, gap: 9)
  }

  /// Given a large widget, then its handle takes touches 16 points further in, up and to the left: a 60-point square but for
  /// the strips along the right and bottom edges, where a neighbour's − reaches in.
  @Test func aLargeWidgetsHandleReachesSixteenPointsFurtherIn() {
    #expect(more(300, 300) == Box(minX: 257, minY: 257, maxX: 292, maxY: 292))
  }

  /// Given every widget size from a 57-point cell to a page's width, then what the handle gains stays inside the widget, clear
  /// of the neighbours' −s past its right and bottom edges and of its own − at the top-left, and no further out than its
  /// square.
  @Test func itNeverReachesAMinusNorFurtherOut() {
    for w in stride(from: 57.0, through: 420, by: 3) {
      for h in stride(from: 57.0, through: 700, by: 7) {
        guard let more = more(w, h) else { continue }
        let ownMinus = Box(minX: -17, minY: -17, maxX: 27, maxY: 27)
        #expect(!more.meets(ownMinus), "\(w)×\(h)")
        #expect(more.maxX <= w - 8 && more.maxY <= h - 8, "\(w)×\(h): clear of the neighbours' −s")
        #expect(more.minX >= w - 43 && more.minY >= h - 43, "\(w)×\(h): 16 points at most")
      }
    }
  }

  /// Given a 57-point tile, as on the iPad, then its handle gains only what lies beside its own −.
  @Test func aTileGainsOnlyWhatIsBesideItsMinus() {
    #expect(more(57, 57) == Box(minX: 27, minY: 27, maxX: 49, maxY: 49))
  }
}
