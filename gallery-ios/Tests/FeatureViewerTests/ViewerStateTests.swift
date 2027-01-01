import CoreAPI
import CoreModel
import Foundation
import Testing
import UITimeline
@testable import FeatureViewer

func list(_ keys: [Int64], days: [Int32]? = nil, flags: [UInt32]? = nil) -> TimelineIndex {
  TimelineIndex(IndexSnapshot(
    version: 1, keysLow: keys, days: days ?? keys.map { _ in 100 }, colors: keys.map { _ in 0 }, flags: flags ?? keys.map { _ in 0 }))
}

private func key(_ n: Int64) -> RowKey { RowKey(low: n) }

/// When the controls show (`asset_page_controls_test.dart` and more).
struct ViewerControlsTests {
  @Test func zoomHidesThemAndRestoresThem() {
    var c = ViewerControls()
    c.zoomed = true
    #expect(!c.visible)
    c.zoomed = false
    #expect(c.visible)
  }

  @Test func hiddenBeforeTheZoomTheyStayHidden() {
    var c = ViewerControls()
    c.show(false)
    c.zoomed = true
    c.zoomed = false
    #expect(!c.visible)
  }

  @Test func videosOpenWithThemHidden() {
    var c = ViewerControls()
    c.opened(video: true)
    #expect(!c.visible)
    #expect(c.tap(x: 200, width: 400, navigates: false, rtl: false) == .toggled && c.visible)
    var photo = ViewerControls()
    photo.opened(video: false)
    #expect(photo.visible)
  }

  @Test func detailsAndAPullHideThemAndTheUsersChoiceOutlivesBoth() {
    var c = ViewerControls()
    c.details = 0.39
    #expect(c.visible)
    c.details = 0.4
    #expect(!c.visible)
    c.details = 0
    c.away = true
    #expect(!c.visible)
    c.away = false
    #expect(c.visible)
  }

  @Test func overAVideoThatPlaysTheyLeaveByThemselves() {
    var c = ViewerControls()
    c.timedOut(playing: false)
    #expect(c.visible)
    c.timedOut(playing: true)
    #expect(!c.visible)
  }

  @Test func whoCannotSeeThemKeepsThem() {
    var c = ViewerControls()
    c.assisted = true
    c.opened(video: true)
    #expect(c.visible)
    c.timedOut(playing: true)
    c.show(false)
    c.zoomed = true
    #expect(c.visible)
    c.details = 1
    #expect(!c.visible, "the details are over them")
  }

  @Test func tapsTurnThePageInTheOuterQuartersIfThatIsWanted() {
    func tap(_ x: Double, _ navigates: Bool = true, rtl: Bool = false) -> ViewerControls.Tap {
      var c = ViewerControls()
      return c.tap(x: x, width: 400, navigates: navigates, rtl: rtl)
    }
    #expect(tap(99) == .previous && tap(301) == .next && tap(100) == .toggled && tap(300) == .toggled)
    #expect(tap(99, rtl: true) == .next && tap(301, rtl: true) == .previous)
    #expect(tap(1, false) == .toggled && tap(399, false) == .toggled)
  }

  @Test func aTapClosesTheDetailsAndDoesNothingToAZoomedPhoto() {
    var c = ViewerControls()
    c.details = 1
    #expect(c.tap(x: 1, width: 400, navigates: true, rtl: false) == .closeDetails && c.wanted)
    c.details = 0
    c.zoomed = true
    #expect(c.tap(x: 1, width: 400, navigates: true, rtl: false) == .nothing && c.wanted)
  }

  @Test func backGoesOneStep() {
    #expect(BackStep.next(zoomed: true, details: true) == .unzoom)
    #expect(BackStep.next(zoomed: false, details: true) == .closeDetails)
    #expect(BackStep.next(zoomed: false, details: false) == .close)
  }
}

/// Where the viewer stands after the list changed.
struct FollowTests {
  private let old = list([1, 2, 3, 4, 5])
  private func after(_ k: Int64, _ new: [Int64]) -> Follow { Follow.after(key(k), old, list(new)) }

  @Test func itStaysWithItsPhoto() {
    #expect(after(3, [9, 8, 1, 2, 3]) == .stay(4))
    #expect(after(3, [3]) == .stay(0))
    #expect(after(3, [5, 4, 3, 2, 1]) == .stay(2))
  }

  @Test func whatWentGivesWayToTheNextThenToTheOneBefore() {
    #expect(after(3, [1, 2, 4, 5]) == .turn(key(4)))
    #expect(after(3, [1, 2, 5]) == .turn(key(5)))
    #expect(after(3, [1, 2]) == .turn(key(2)))
    #expect(after(5, [1, 2, 3, 4]) == .turn(key(4)))
  }

  @Test func anotherListIsEnteredWhereItWas() {
    #expect(after(4, [11, 12, 13, 14, 15, 16]) == .turn(key(14)))
    #expect(after(5, [11, 12]) == .turn(key(12)))
    #expect(Follow.after(key(99), old, list([7, 8])) == .turn(key(7)), "it was never in it")
  }

  /// 7 was put on top of the stack 3 stood for.
  @Test func theOneShownOfAStackIsFollowedWhereItIsListedNow() {
    #expect(Follow.after(key(3), old, list([1, 2, 4, 5, 7]), shown: key(7)) == .turn(key(7)))
    #expect(Follow.after(key(3), old, list([7, 3]), shown: key(7)) == .stay(1), "both are listed")
    #expect(Follow.after(key(3), old, list([1, 2, 4, 5]), shown: key(7)) == .turn(key(4)), "neither is")
  }

  @Test func nothingLeftClosesIt() {
    #expect(after(3, []) == .close)
    #expect(Follow.after(key(3), list([]), list([])) == .close)
  }

  @Test func aFarNeighborIsFoundWithinReach() {
    let long = list((0..<2000).map(Int64.init))
    #expect(Follow.after(key(1000), long, list([1300])) == .turn(key(1300)))
    #expect(Follow.after(key(1000), long, list([700])) == .turn(key(700)))
  }
}

/// A part of a long list in a scroll view.
struct PageWindowTests {
  @Test(arguments: [false, true])
  func everyPositionHasAPlaceAndIsFoundThere(_ rtl: Bool) {
    for count in [1, 2, 7, 2000] {
      for at in [0, count / 2, count - 1] {
        let w = PageWindow(count: count, around: at, radius: 50, rtl: rtl)
        #expect(w.range.contains(at) && w.range.count <= 101)
        for i in w.range { #expect(w.position(atX: w.x(of: i, pitch: 400), pitch: 400) == i) }
        #expect(w.width(pitch: 400) == Double(w.range.count) * 400)
        #expect(w.range.map { w.slot(of: $0) }.sorted() == Array(0..<w.range.count))
      }
    }
  }

  @Test func theNextPhotoIsToTheRightOrRightToLeftToTheLeft() {
    let l = PageWindow(count: 9, around: 4, rtl: false), r = PageWindow(count: 9, around: 4, rtl: true)
    #expect(l.x(of: 5, pitch: 10) > l.x(of: 4, pitch: 10) && r.x(of: 5, pitch: 10) < r.x(of: 4, pitch: 10))
    #expect(l.x(of: 0, pitch: 10) == 0 && r.x(of: 8, pitch: 10) == 0)
  }

  @Test func outsideItTheEndsAnswer() {
    let w = PageWindow(count: 5, around: 2, rtl: false)
    #expect(w.position(atX: -900, pitch: 10) == 0 && w.position(atX: 900, pitch: 10) == 4 && w.position(atX: .nan, pitch: 10) == 0)
    let none = PageWindow(count: 0, around: 3, rtl: true)
    #expect(none.range.isEmpty && none.width(pitch: 9) == 0 && none.position(atX: 5, pitch: 9) == 0)
  }

  /// In the middle of a swipe the photo in front does not move on screen, whatever the list becomes.
  @Test(arguments: [false, true])
  func aNewListLeavesThePhotoWhereItStands(_ rtl: Bool) {
    for (count, from) in [(10, 0), (10, 4), (10, 9), (3000, 1500)] {
      let w = PageWindow(count: count, around: from, radius: 20, rtl: rtl)
      for (to, new) in [(from, count), (from + 3, count + 3), (max(0, from - 2), count), (0, 1), (0, count), (count + 49, count + 50)] {
        let moved = w.moved(from: from, to: to, count: new)
        #expect(moved.x(of: to, pitch: 416) == w.x(of: from, pitch: 416), "\(from) to \(to) of \(new), rtl \(rtl)")
        #expect(moved.range.contains(to) && moved.range.lowerBound >= 0 && moved.range.upperBound <= new)
        for i in moved.range {
          #expect(moved.slot(of: i) >= 0 && moved.position(atX: moved.x(of: i, pitch: 416), pitch: 416) == i)
        }
        #expect(moved.width(pitch: 416) >= moved.x(of: to, pitch: 416) + 416)
      }
    }
    #expect(PageWindow(count: 5, around: 2, rtl: rtl).moved(from: 2, to: 0, count: 0).range.isEmpty)
  }
}

struct ViewerPlaceTests {
  @Test func itComesBackAsItWas() throws {
    let place = ViewerPlace(key: RowKey(high: 3, low: 4), details: true)
    #expect(try JSONDecoder().decode(ViewerPlace.self, from: JSONEncoder().encode(place)) == place)
  }
}
