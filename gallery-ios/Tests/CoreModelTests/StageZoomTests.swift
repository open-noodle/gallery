import Testing

@testable import CoreModel

/// The same as `StageZoomTest` of the Android app.
struct StageZoomTests {
  private let photo = (width: 300.0, height: 200.0), stage = (width: 320.0, height: 400.0)

  @Test func whatLiesUnderTheFingersStaysThere() {
    var zoom = StageZoom()
    zoom.pinch(2, atX: 100, atY: 0, photo: photo, stage: stage)
    #expect(zoom.scale == 2 && zoom.x == -100)
    zoom.pinch(1.5, atX: 100, atY: 0, photo: photo, stage: stage)
    #expect(zoom.scale == 3 && zoom.x == -200)
  }

  @Test func itIsNeverSmallerThanItFitsNorLargerThanFourTimes() {
    var zoom = StageZoom()
    zoom.pinch(0.5, atX: 50, atY: 50, photo: photo, stage: stage)
    #expect(zoom == StageZoom() && !zoom.isZoomed)
    zoom.pinch(9, atX: 0, atY: 0, photo: photo, stage: stage)
    #expect(zoom.scale == 4 && zoom.isZoomed)
    zoom.pan(500, 0, photo: photo, stage: stage)
    zoom.pinch(0.1, atX: 90, atY: 10, photo: photo, stage: stage)
    #expect(zoom == StageZoom())
  }

  @Test func thePhotoKeepsToTheEdgesItReaches() {
    var zoom = StageZoom()
    zoom.pan(50, 50, photo: photo, stage: stage)
    #expect(zoom == StageZoom(), "all of it is there already")
    zoom.pinch(2, atX: 0, atY: 0, photo: photo, stage: stage)
    zoom.pan(900, 900, photo: photo, stage: stage)
    #expect(zoom.x == 140 && zoom.y == 0, "as high as the stage, so it stays in the middle")
    zoom.pan(-900, 0, photo: photo, stage: stage)
    #expect(zoom.x == -140)
  }
}
