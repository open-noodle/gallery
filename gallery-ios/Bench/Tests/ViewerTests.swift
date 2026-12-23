import AVFoundation
import CoreAPI
import CoreModel
@testable @_spi(Bench) import FeatureViewer
@testable import GalleryBench
import GalleryImages
@_spi(Bench) import UIMotion
@testable @_spi(Bench) import UITimeline
import UIDesign
import XCTest

/// The viewer over a grid in a window of its own. Its motion stands still between steps.
@MainActor final class ViewerTests: XCTestCase {
  private var window: UIWindow!
  private var root: UIViewController!
  private var timeline: GalleryBench.Timeline!
  private var viewing: Viewing!
  private var acting: Acting?
  private var grid: GridView!
  private var viewer: ViewerController!
  private var closed = 0
  private var heard: [Haptic] = []
  private let frame = 1.0 / 120

  override func setUp() async throws {
    ViewerController.slowness = .infinity
    ViewerController.motion = .full
    Haptics.shared.heard = { [weak self] in self?.heard.append($0) }
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    window = UIWindow(windowScene: scene)
    window.windowLevel = .normal + 1
    root = UIViewController()
    root.view.backgroundColor = .systemBackground
    window.rootViewController = root
    window.makeKeyAndVisible()
    timeline = GalleryBench.Timeline(Options())
    viewing = Viewing(timeline, Options())
    ViewerController.slowness = .infinity
    grid = GridView(timeline.model.thumbs)
    grid.head = 140
    grid.foot = 130
    root.view.addSubview(grid)
    grid.frame = root.view.bounds
    timeline.model.attach(grid)
    root.view.layoutIfNeeded()
  }

  override func tearDown() async throws {
    ViewerController.slowness = 1
    ViewerController.motion = nil
    Haptics.shared.heard = { _ in }
    viewer?.dismiss(animated: false)
    await wait(0.1)
    window.isHidden = true
    window = nil
    viewer = nil
    acting = nil
    viewing = nil
    grid = nil
  }

  private func wait(_ s: Double) async { try? await Task.sleep(for: .seconds(s)) }

  /// The viewer with the app's actions in its bar, registered as the bench registers them (`Acting`): since
  /// 24e35586a99 the viewer has no buttons of its own beyond Details, and the bench's `Viewing` no stand-ins for them.
  private func withActions(_ change: (inout Options) -> Void = { _ in }) {
    var o = Options()
    change(&o)
    viewing = Viewing(timeline, o)
    acting = Acting(viewing, o)
  }

  /// Until it is so, on a busy Mac.
  private func until(_ what: String, line: UInt = #line, _ so: () -> Bool) async {
    for _ in 0..<600 where !so() { await wait(0.02) }
    XCTAssertTrue(so(), what, line: line)
  }

  private func first(_ fits: (Fx) -> Bool, after n: Int = 0) throws -> RowKey {
    let i = try XCTUnwrap((n..<timeline.index.size).first { fits(Fixtures.photos[timeline.account.source(timeline.index.key($0))]) })
    return timeline.index.key(i)
  }

  private func show(_ key: RowKey, from tile: Bool = true, kind: ViewerSurfaceKind = .normal, ready: Bool = true) async {
    grid.reveal(key)
    if ready {
      _ = await viewing.services.rows.load(key)
      _ = await timeline.model.thumbs.covers.load(key, .small)
    }
    let v = ViewerController(viewing.services, over: viewing.surface, at: key, from: tile ? grid.rect(key) : nil, kind: kind)
    v.onClosed = { [weak self] _ in self?.closed += 1 }
    viewer = v
    ViewerPresenter.present(v, in: window)
    await until("it is there") { v.viewIfLoaded?.window != nil && (v.flight.isFlying || !v.pager.isHidden) }
  }

  private func fly(_ steps: Int = 400) {
    for _ in 0..<steps where viewer.flight.isFlying { viewer.step(frame) }
  }

  private func opened(_ key: RowKey, from tile: Bool = true, kind: ViewerSurfaceKind = .normal) async {
    await show(key, from: tile, kind: kind)
    fly()
    XCTAssertFalse(viewer.pager.isHidden)
  }

  private func near(_ a: CGRect, _ b: CGRect, _ d: CGFloat = 1) -> Bool {
    abs(a.midX - b.midX) < d && abs(a.midY - b.midY) < d && abs(a.width - b.width) < d && abs(a.height - b.height) < d
  }

  private var flyer: CGRect { CGRect(
    x: viewer.flyer.center.x - viewer.flyer.bounds.width / 2, y: viewer.flyer.center.y - viewer.flyer.bounds.height / 2,
    width: viewer.flyer.bounds.width, height: viewer.flyer.bounds.height) }

  private final class Finger: UIPanGestureRecognizer {
    var now = State.began, moved = CGPoint.zero, speed = CGPoint.zero, at = CGPoint(x: 200, y: 400)
    override var state: State {
      get { now }
      set { now = newValue }
    }

    override func translation(in v: UIView?) -> CGPoint { moved }
    override func velocity(in v: UIView?) -> CGPoint { speed }
    override func location(in v: UIView?) -> CGPoint { at }
  }

  private let finger = Finger()
  private func down(_ speed: CGPoint = CGPoint(x: 0, y: 100)) {
    finger.now = .began
    finger.moved = .zero
    finger.speed = speed
    viewer.panned(finger)
  }

  private func drag(_ x: CGFloat, _ y: CGFloat) {
    finger.now = .changed
    finger.moved = CGPoint(x: x, y: y)
    viewer.panned(finger)
  }

  private func up(_ speed: CGPoint = .zero, _ state: UIGestureRecognizer.State = .ended) {
    finger.now = state
    finger.speed = speed
    viewer.panned(finger)
  }

  private var photo: RowKey { get throws { try first { !$0.video && !$0.motion && $0.burst.isEmpty } } }

  // MARK: 15.1

  /// The title names the day as the details do, in one style: the details' date line is the title, then the time. For a photo
  /// of this year and of another (a long weekday without the year stood over "Sun, 29 Nov 2026").
  func testTheTitleSaysTheDayAsTheDetailsDo() async throws {
    let text = DetailsText(viewing.services.strings)
    for key in [try photo, try first({ !$0.video && !$0.motion && $0.burst.isEmpty }, after: timeline.index.size / 2)] {
      await opened(key)
      let row = try await viewing.services.library.row(key)
      let facts = try await viewing.services.library.facts(key)
      let details = text.date(DetailsText.moment(try XCTUnwrap(row), facts))
      await until("the title") { !(viewer.chrome.state?.title ?? "").isEmpty }
      let title = try XCTUnwrap(viewer.chrome.state?.title)
      XCTAssertTrue(details.hasPrefix(title + DetailsText.separator), "title \(title), details \(details)")
      viewer.dismiss(animated: false)
      await wait(0.1)
    }
  }

  func testItOpensFromItsTileAndNothingIsDecodedOnTheWay() async throws {
    let key = try photo
    await show(key)
    let cell = try XCTUnwrap(grid.rect(key))
    XCTAssertTrue(near(flyer, cell), "\(flyer) \(cell)")
    XCTAssertEqual(grid.open, key, "its tile is empty")
    XCTAssertTrue(grid.hold && timeline.model.thumbs.hold)
    XCTAssertEqual(viewer.page?.isAwake, false, "no picture is asked for")
    for _ in 0..<5 { viewer.step(frame) }
    XCTAssertGreaterThan(flyer.width, cell.width * 1.2)
    XCTAssertTrue(viewer.backdrop.alpha > 0.1 && viewer.backdrop.alpha < 1)
    fly()
    XCTAssertTrue(viewer.flyer.isHidden && !viewer.pager.isHidden && viewer.backdrop.alpha == 1)
    XCTAssertFalse(grid.hold)
    XCTAssertEqual(viewer.page?.isAwake, true)
    let page = try XCTUnwrap(viewer.page)
    XCTAssertTrue(near(page.stage.convert(page.stage.bounds, to: viewer.view), page.fit))
    XCTAssertEqual(heard, [], "opening is silent")
  }

  func testWithoutASmallPictureTheSquareFliesAndTheWholeOneFadesIn() async throws {
    let key = try first { !$0.video && $0.ratio > 1.3 && $0.burst.isEmpty && !$0.motion }
    timeline.model.thumbs.covers.clear()
    await show(key, ready: false)
    XCTAssertEqual(viewer.page?.flying.isWhole, false)
    fly()
    await until("the picture came") { (viewer.page?.image.image?.size.width ?? 0) > 800 }
    let page = try XCTUnwrap(viewer.page)
    XCTAssertEqual(page.fit.width / page.fit.height, Fixtures.photos[timeline.account.source(key)].ratio, accuracy: 0.02)
  }

  func testItClosesIntoItsTileWhereverThatIsByThen() async throws {
    let key = try photo
    await opened(key)
    timeline.apply(.insertMany)
    await until("the list changed") { timeline.index.size > 0 && grid.index === timeline.index }
    grid.setOffset(grid.offset + 60)
    viewer.close()
    XCTAssertEqual(viewer.flight.phase, .closing)
    for _ in 0..<5 { viewer.step(frame) }
    // And again on the way.
    grid.setOffset(max(0, grid.offset - 40))
    let cell = try XCTUnwrap(grid.rect(key))
    viewer.step(frame)
    XCTAssertTrue(near(viewer.flight.target, cell))
    fly()
    await until("closed") { closed == 1 && viewer.presentingViewController == nil }
    XCTAssertNil(grid.open)
    XCTAssertFalse(grid.hold)
  }

  func testATileThatIsOffTheScreenIsBroughtThereFirst() async throws {
    let key = try photo
    await opened(key)
    let far = timeline.index.key(3000)
    viewer.turn(to: far)
    grid.setOffset(0)
    XCTAssertNil(grid.rect(far))
    viewer.close()
    XCTAssertNotNil(grid.rect(far))
    XCTAssertEqual(viewer.flight.phase, .closing)
    fly()
    await until("closed") { closed == 1 }
  }

  func testAPhotoThatGoesWhileItFliesHomeIsGoneWithoutATrace() async throws {
    let key = try photo
    await opened(key)
    viewer.close()
    for _ in 0..<5 { viewer.step(frame) }
    timeline.remove(key)
    await wait(0.05)
    viewer.step(frame)
    await until("closed") { closed == 1 }
    XCTAssertNil(grid.open)
    XCTAssertEqual(closed, 1)
  }

  func testAPhotoThatGoesWhileItOpensGivesWayToTheNext() async throws {
    let key = try photo, next = timeline.index.key(try XCTUnwrap(timeline.index.find(key)) + 1)
    await show(key)
    for _ in 0..<4 { viewer.step(frame) }
    timeline.remove(key)
    await until("the next") { viewer.key == next }
    XCTAssertFalse(viewer.flight.isMoving)
    XCTAssertTrue(viewer.flyer.isHidden && !viewer.pager.isHidden && viewer.backdrop.alpha == 1)
  }

  func testWithoutATileItFadesInAndOut() async throws {
    let key = try photo
    timeline.model.go(.years)
    await show(key, from: false)
    XCTAssertFalse(viewer.flight.isMoving)
    viewer.close()
    XCTAssertFalse(viewer.flight.isMoving)
    await until("closed") { closed == 1 }
  }

  func testReducedNothingMovesOrShrinks() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    let key = try photo
    await show(key)
    XCTAssertFalse(viewer.flight.isMoving)
    viewer.close()
    XCTAssertTrue(viewer.pager.transform.isIdentity)
    await until("closed") { closed == 1 }
    XCTAssertTrue(viewer.pager.transform.isIdentity)
  }

  func testAFingerCatchesItOnTheWayAndItGoesOnFromThere() async throws {
    let key = try photo
    await show(key)
    for _ in 0..<5 { viewer.step(frame) }
    let before = flyer
    XCTAssertTrue(viewer.gestureRecognizerShouldBegin(viewer.pan))
    down()
    XCTAssertTrue(near(flyer, before, 0.01))
    drag(30, 0)
    XCTAssertEqual(flyer.midX, before.midX + 30, accuracy: 0.01)
    XCTAssertEqual(flyer.width, before.width, accuracy: 0.01)
    up(CGPoint(x: 100, y: 0))
    XCTAssertEqual(viewer.flight.velocity.dx, 100)
    fly()
    XCTAssertFalse(viewer.pager.isHidden)
  }

  func testCaughtOnTheWayHomeItStaysOpen() async throws {
    let key = try photo
    await opened(key)
    viewer.close()
    for _ in 0..<4 { viewer.step(frame) }
    down()
    up()
    fly()
    await wait(0.1)
    XCTAssertEqual(closed, 0)
    XCTAssertFalse(viewer.pager.isHidden)
    XCTAssertEqual(grid.open, key)
    XCTAssertTrue(viewer.controls.visible)
  }

  func testPulledFarOrFastItClosesAndTellsItOnce() async throws {
    await opened(try photo)
    down()
    drag(0, viewer.view.bounds.height * 0.11)
    up()
    XCTAssertEqual(viewer.flight.phase, .opening, "not far enough")
    fly()
    XCTAssertEqual(heard, [])
    down()
    drag(0, viewer.view.bounds.height * 0.13)
    drag(0, viewer.view.bounds.height * 0.1)
    drag(0, viewer.view.bounds.height * 0.13)
    up()
    XCTAssertEqual(viewer.flight.phase, .closing)
    XCTAssertEqual(heard, [.end])
    down()
    up()
    fly()
    down()
    drag(0, 10)
    up(CGPoint(x: 0, y: 901))
    XCTAssertEqual(viewer.flight.phase, .closing)
    XCTAssertEqual(heard, [.end, .end])
  }

  func testACancelledPullPutsEverythingBack() async throws {
    await opened(try photo)
    down()
    drag(20, 500)
    XCTAssertFalse(viewer.controls.visible)
    up(CGPoint(x: 0, y: 2000), .cancelled)
    fly()
    XCTAssertTrue(viewer.controls.visible && !viewer.pager.isHidden && viewer.backdrop.alpha == 1)
    XCTAssertEqual(heard, [])
  }

  func testTheScreenTurnsWhileItOpens() async throws {
    await show(try photo)
    for _ in 0..<4 { viewer.step(frame) }
    let b = window.bounds
    window.frame = CGRect(x: 0, y: 0, width: b.height, height: b.width)
    viewer.view.frame = window.bounds
    viewer.view.setNeedsLayout()
    viewer.view.layoutIfNeeded()
    fly()
    XCTAssertFalse(viewer.pager.isHidden)
    let page = try XCTUnwrap(viewer.page)
    XCTAssertTrue(near(page.stage.convert(page.stage.bounds, to: viewer.view), page.fit))
    XCTAssertEqual(page.bounds.width, b.height, accuracy: 1)
  }

  func testATapOfTheBackButtonOnTheWayTurnsItAround() async throws {
    await show(try photo)
    for _ in 0..<5 { viewer.step(frame) }
    let v = viewer.flight.velocity, at = flyer
    viewer.close()
    XCTAssertEqual(viewer.flight.velocity, v)
    XCTAssertTrue(near(flyer, at, 0.01))
    fly()
    await until("closed") { closed == 1 }
  }

  // MARK: 15.2, 15.7

  func testZoomHidesTheControlsAndAReplacedPhotoIsNotZoomed() async throws {
    let key = try photo, next = timeline.index.key(try XCTUnwrap(timeline.index.find(key)) + 1)
    await opened(key)
    ViewerController.motion = MotionPolicy(reduced: true)
    let page = try XCTUnwrap(viewer.page)
    page.toggleZoom(CGPoint(x: 200, y: 400), MotionPolicy(reduced: true))
    XCTAssertEqual(page.zoom.zoomScale, max(2.5, page.bounds.height / page.fit.height, page.bounds.width / page.fit.width), accuracy: 0.01)
    XCTAssertFalse(viewer.controls.visible)
    XCTAssertFalse(viewer.pager.scroll.isScrollEnabled)
    XCTAssertFalse(viewer.gestureRecognizerShouldBegin(viewer.pan), "a drag pans the photo")
    await until("sharper") { (page.image.image?.size.width ?? 0) > 1300 || page.image.image != nil }
    timeline.remove(key)
    await until("the next") { viewer.key == next }
    XCTAssertEqual(viewer.page?.zoomed, false)
    XCTAssertTrue(viewer.controls.visible && viewer.pager.scroll.isScrollEnabled)
  }

  func testBackUnzoomsThenClosesTheDetailsThenTheViewer() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    await opened(try photo)
    let page = try XCTUnwrap(viewer.page)
    page.toggleZoom(CGPoint(x: 200, y: 400), MotionPolicy(reduced: true))
    viewer.escapeKey()
    XCTAssertFalse(page.zoomed)
    viewer.showDetails()
    XCTAssertEqual(viewer.info.target, 1)
    viewer.escapeKey()
    XCTAssertEqual(viewer.info.target, 0)
    viewer.escapeKey()
    await until("closed") { closed == 1 }
  }

  func testItFollowsItsPhotoAndClosesWhenNothingIsLeft() async throws {
    let key = try photo
    await opened(key)
    timeline.apply(.insertMany)
    await wait(0.1)
    XCTAssertEqual(viewer.key, key)
    XCTAssertEqual(viewer.page?.key, key)
    let page = try XCTUnwrap(viewer.page)
    XCTAssertEqual(page.convert(page.bounds, to: viewer.view).minX, 0, accuracy: 0.5)
    timeline.model.update(.empty)
    await until("closed") { closed == 1 }
  }

  /// A list that changes in the middle of a swipe moves nothing on screen.
  func testAListThatChangesInASwipeLeavesThePhotoUnderTheFinger() async throws {
    let key = timeline.index.key(500)
    await opened(key)
    let pager = viewer.pager!
    pager.scroll.contentOffset.x += 100
    let page = try XCTUnwrap(viewer.page), x = page.convert(page.bounds, to: viewer.view).minX
    XCTAssertEqual(x, -100, accuracy: 0.5)
    let s = timeline.index.snapshot
    let more = IndexSnapshot(
      version: 99, keysLow: (0..<7).map { -100 - $0 } + s.keysLow, days: [Int32](repeating: s.days[0], count: 7) + s.days,
      colors: [UInt32](repeating: 0, count: 7) + s.colors, flags: [UInt32](repeating: 0, count: 7) + s.flags)
    // What adopting does while a finger is down.
    let moved = PageWindow(count: s.count, around: 500, rtl: false).moved(from: 500, to: 507, count: more.count)
    XCTAssertEqual(moved.x(of: 507, pitch: 418), PageWindow(count: s.count, around: 500, rtl: false).x(of: 500, pitch: 418))
    XCTAssertLessThanOrEqual(pager.pages.count, 3)
  }

  // MARK: 15.3, 15.4

  private var video: RowKey { get throws { try first { $0.video } } }

  func testAVideoOpensWithItsControlsHiddenAndPlays() async throws {
    await opened(try video)
    XCTAssertFalse(viewer.controls.visible)
    await until("it plays") { viewer.session?.status == .playing }
    XCTAssertTrue(UIApplication.shared.isIdleTimerDisabled)
    viewer.spaceKey()
    await until("paused") { viewer.session?.status == .paused }
    XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled)
    XCTAssertGreaterThan(viewer.session?.duration ?? 0, 10)
  }

  /// Given something else keeping the screen on (the benchmark, a backup), when a video plays and pauses, the screen stays on:
  /// a video letting go puts no other holder's screen to sleep.
  func testAPausedVideoLeavesAnotherHoldersScreenOn() async throws {
    let other = NSObject()
    KeepAwake.set(true, by: other)
    defer { KeepAwake.set(false, by: other) }
    await opened(try video)
    await until("it plays") { viewer.session?.status == .playing }
    viewer.spaceKey()
    await until("paused") { viewer.session?.status == .paused }
    XCTAssertTrue(UIApplication.shared.isIdleTimerDisabled)
    KeepAwake.set(false, by: other)
    XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled)
  }

  func testItPlaysOnWhileTheNextPhotoIsDraggedInAndEndsWhenThatIsThere() async throws {
    let key = try video
    await opened(key)
    await until("it plays") { viewer.session?.status == .playing }
    let session = viewer.session
    viewer.pager.scroll.contentOffset.x += viewer.view.bounds.width * 0.7
    XCTAssertTrue(viewer.session === session && session?.plays == true)
    XCTAssertEqual(viewer.key, key)
    viewer.pager.scrollViewDidEndDecelerating(viewer.pager.scroll)
    XCTAssertNotEqual(viewer.key, key)
    await until("ended") { !UIApplication.shared.isIdleTimerDisabled }
    XCTAssertNil(viewer.session)
  }

  func testDetailsThePullAndTheAppGoingAwayHoldIt() async throws {
    await opened(try video)
    await until("it plays") { viewer.session?.status == .playing }
    viewer.showDetails()
    await until("held") { viewer.session?.plays == false }
    viewer.back()
    await until("plays again") { viewer.session?.plays == true }
    viewer.wentAway()
    await until("held") { viewer.session?.plays == false }
    viewer.cameBack()
    await until("plays again") { viewer.session?.plays == true }
    down()
    await until("held") { viewer.session?.plays == false }
    XCTAssertTrue(viewer.flyer.layer.sublayers?.contains { $0 is AVPlayerLayer } == true, "the picture it stands at flies along")
    up()
    fly()
    await until("plays again") { viewer.session?.plays == true }
    XCTAssertTrue(viewer.page?.stage.layer.sublayers?.contains { $0 is AVPlayerLayer } == true)
  }

  func testAMotionPhotoPlaysOnceFromItsButton() async throws {
    await opened(try first { $0.motion })
    XCTAssertNil(viewer.session)
    XCTAssertFalse(viewer.chrome.motionButton.isHidden)
    viewer.chrome.motion()
    XCTAssertTrue(viewer.motionOn)
    await until("it plays") { viewer.session?.status == .playing }
    viewer.chrome.motion()
    XCTAssertFalse(viewer.motionOn)
    XCTAssertNil(viewer.session)
    XCTAssertTrue(viewer.controls.visible)
  }

  func testAStillPhotoHasNoMotionButton() async throws {
    await opened(try photo)
    XCTAssertTrue(viewer.chrome.motionButton.isHidden)
    XCTAssertTrue(viewer.videoControls.isHidden)
  }

  // MARK: 15.5, 15.6, 15.8

  func testAStackShowsItsPhotos() async throws {
    let key = try first { !$0.burst.isEmpty && !$0.video }
    await opened(key)
    await until("the strip") { !viewer.stackStrip.isHidden }
    let n = Fixtures.photos[timeline.account.source(key)].burst.count + 1
    viewer.stackStrip.pick(n - 1)
    XCTAssertEqual(viewer.page?.shown?.ref.row.high, 1)
    XCTAssertEqual(heard, [.fastTick])
    XCTAssertEqual(viewer.key, key, "the place in the list stays")
    viewer.stackStrip.pick(0)
    XCTAssertEqual(viewer.page?.shown?.ref.row, key)
  }

  func testInTheTrashThereIsNoStrip() async throws {
    withActions {
      $0.surface = "trash"
      $0.kind = "trash"
    }
    let key = try first { !$0.burst.isEmpty && !$0.video }
    await opened(key, kind: .trash)
    await wait(0.2)
    XCTAssertTrue(viewer.stackStrip.isHidden)
    // The viewer's own photo, in the trash: Restore, Details, Delete.
    XCTAssertEqual(viewer.chrome.state?.bars.bar, [.item(.action(.restoreTrash)), .info, .item(.action(.delete))])
  }

  func testDetailsArePulledUpAndTickOncePerCrossing() async throws {
    await opened(try photo)
    down(CGPoint(x: 0, y: -100))
    let h = viewer.view.bounds.height
    for y in stride(from: 0, through: 0.3, by: 0.05) { drag(0, -h * y) }
    XCTAssertEqual(heard, [.threshold])
    up()
    XCTAssertEqual(viewer.info.target, 1)
    for _ in 0..<400 { viewer.step(frame) }
    XCTAssertEqual(viewer.info.value, 1)
    let panel = try XCTUnwrap(viewer.panel?.view)
    XCTAssertEqual(panel.frame.height, h * 0.56, accuracy: 1)
    XCTAssertFalse(viewer.controls.visible)
    down()
    drag(0, h * 0.1)
    up(CGPoint(x: 0, y: 700))
    XCTAssertEqual(viewer.info.target, 0)
    for _ in 0..<400 { viewer.step(frame) }
    await until("controls") { viewer.controls.visible }
    XCTAssertTrue(viewer.pager.transform.isIdentity)
  }

  func testNextToALandscapePhotoTheDetailsAreAtTheSide() async throws {
    await opened(try photo)
    viewer.view.frame = CGRect(x: 0, y: 0, width: 900, height: 500)
    viewer.view.layoutIfNeeded()
    ViewerController.motion = MotionPolicy(reduced: true)
    viewer.showDetails()
    let panel = try XCTUnwrap(viewer.panel?.view)
    XCTAssertEqual(panel.frame.width, 900 * 0.42, accuracy: 1)
    XCTAssertEqual(panel.frame.maxX, 900, accuracy: 1)
    XCTAssertLessThan(viewer.pager.frame.midX, 450)
  }

  func testRightToLeftEverythingChangesSides() async throws {
    await opened(try photo)
    viewer.view.semanticContentAttribute = .forceRightToLeft
    for v in [viewer.chrome, viewer.strip, viewer.videoControls] as [UIView] { v.semanticContentAttribute = .forceRightToLeft }
    viewer.view.setNeedsLayout()
    viewer.view.layoutIfNeeded()
    await until("turned") { viewer.pager.rtl && viewer.strip.rtl }
    XCTAssertGreaterThan(viewer.chrome.backButton.frame.midX, viewer.view.bounds.midX)
    let key = viewer.key, i = try XCTUnwrap(timeline.index.find(key))
    viewer.leftKey()
    viewer.pager.scrollViewDidEndScrollingAnimation(viewer.pager.scroll)
    await until("the next is on the left") { viewer.key == timeline.index.key(i + 1) }
  }

  func testArrowKeysTurnThePage() async throws {
    let key = timeline.index.key(40)
    ViewerController.motion = MotionPolicy(reduced: true)
    await opened(key)
    viewer.rightKey()
    XCTAssertEqual(viewer.key, timeline.index.key(41))
    viewer.leftKey()
    viewer.leftKey()
    XCTAssertEqual(viewer.key, timeline.index.key(39))
    viewer.upKey()
    XCTAssertEqual(viewer.info.target, 1)
  }

  func testAtTheEndsThereIsNothingMore() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    await opened(timeline.index.key(0))
    viewer.leftKey()
    XCTAssertEqual(viewer.key, timeline.index.key(0))
    XCTAssertFalse(viewer.accessibilityScroll(.previous))
    XCTAssertTrue(viewer.accessibilityScroll(.next))
    XCTAssertEqual(viewer.key, timeline.index.key(1))
  }

  func testTheStatusBarIsLightAndHidesOnlyWithTheControls() async throws {
    await opened(try photo)
    XCTAssertEqual(viewer.preferredStatusBarStyle, .lightContent)
    XCTAssertFalse(viewer.prefersStatusBarHidden)
    viewer.page?.toggleZoom(.zero, MotionPolicy(reduced: true))
    XCTAssertFalse(viewer.prefersStatusBarHidden)
    viewer.page?.unzoom(MotionPolicy(reduced: true))
    viewer.spaceKey()
    XCTAssertTrue(viewer.prefersStatusBarHidden)
  }

  /// The date over the photo: found by a tap, a heading and a button to VoiceOver, and not there without words.
  func testTheDateOpensTheDetailsAndNothingElse() async throws {
    await opened(try photo)
    await until("the title") { !(viewer.chrome.state?.title ?? "").isEmpty }
    viewer.view.layoutIfNeeded()
    let chrome = viewer.chrome, when = chrome.when
    let centre = CGPoint(x: chrome.titleGlass.frame.midX, y: chrome.titleGlass.frame.midY)
    XCTAssertTrue(chrome.hitTest(centre, with: nil) === when)
    XCTAssertGreaterThanOrEqual(when.bounds.height, 44)
    XCTAssertEqual(when.accessibilityTraits, [.header, .button])
    XCTAssertTrue(try XCTUnwrap(when.accessibilityLabel).hasPrefix(try XCTUnwrap(chrome.state?.title)))
    let key = viewer.key
    when.sendActions(for: .touchUpInside)
    XCTAssertEqual(viewer.info.target, 1)
    XCTAssertEqual(viewer.key, key)
    viewer.escapeKey()
    XCTAssertEqual(viewer.info.target, 0)
    chrome.titleGlass.isHidden = true
    XCTAssertNil(chrome.hitTest(centre, with: nil))
  }

  func testEveryButtonHasAName() async throws {
    await opened(try first { $0.motion })
    func buttons(_ v: UIView) -> [UIControl] { (v as? UIControl).map { [$0] } ?? v.subviews.flatMap(buttons) }
    for b in buttons(viewer.chrome) + buttons(viewer.videoControls) where !b.isHidden {
      XCTAssertFalse((b.accessibilityLabel ?? "").isEmpty, "\(b)")
      if b.bounds.width > 0, b.superview is UIStackView || b.superview === viewer.chrome { XCTAssertGreaterThanOrEqual(b.bounds.height, 44) }
    }
    XCTAssertFalse((viewer.page?.image.accessibilityLabel ?? "").isEmpty)
    XCTAssertEqual(viewer.page?.image.accessibilityCustomActions?.count, 5)
  }

  // MARK: VoiceOver, Voice Control and keys

  private func act(_ name: String, line: UInt = #line) throws -> Bool {
    let actions = try XCTUnwrap(viewer.page?.image.accessibilityCustomActions, line: line)
    let action = try XCTUnwrap(actions.first { $0.name == name }, "no \(name) in \(actions.map(\.name))", line: line)
    return try XCTUnwrap(action.actionHandler, line: line)(action)
  }

  /// VoiceOver offers the actions of the element in focus: the photo, not the controller around it.
  func testThePhotoInFocusCarriesNextPreviousZoomDetailsAndClose() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    let key = try photo
    let at = try XCTUnwrap(timeline.index.find(key))
    await opened(key)
    XCTAssertEqual(
      viewer.page?.image.accessibilityCustomActions?.map(\.name), ["Next photo", "Previous photo", "Zoom in", "Details", "Close"])
    XCTAssertTrue(viewer.page?.image.accessibilityTraits.contains(.image) == true)
    XCTAssertTrue(try act("Next photo"))
    XCTAssertEqual(viewer.key, timeline.index.key(at + 1))
    XCTAssertTrue(try act("Previous photo"))
    XCTAssertEqual(viewer.key, key)
    XCTAssertTrue(try act("Zoom in"))
    XCTAssertEqual(viewer.page?.zoomed, true)
    XCTAssertEqual(viewer.page?.image.accessibilityCustomActions?[2].name, "Zoom out")
    XCTAssertTrue(try act("Zoom out"))
    XCTAssertEqual(viewer.page?.zoomed, false)
    XCTAssertTrue(try act("Details"))
    XCTAssertEqual(viewer.info.target, 1)
    viewer.escapeKey()
    XCTAssertTrue(try act("Close"))
    await until("closed") { closed == 1 }
  }

  /// Every new page gets them, not only the first.
  func testAPhotoTurnedToHasTheActionsToo() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    await opened(try photo)
    viewer.rightKey()
    XCTAssertEqual(viewer.page?.image.accessibilityCustomActions?.count, 5)
  }

  /// What it was opened over is out of every assistive technology's reach while it is up, and back once it closed.
  func testTheListBehindIsHiddenWhileItIsUpAndComesBack() async throws {
    ViewerController.motion = MotionPolicy(reduced: true)
    XCTAssertFalse(root.view.accessibilityElementsHidden)
    await opened(try photo)
    XCTAssertTrue(root.view.accessibilityElementsHidden)
    XCTAssertFalse(viewer.view.accessibilityElementsHidden)
    viewer.close()
    await until("closed") { closed == 1 && viewer.presentingViewController == nil }
    XCTAssertFalse(root.view.accessibilityElementsHidden)
  }

  /// Escape goes to the viewer, which is the first responder of the key window. The simulator's test runner cannot send
  /// Escape or Delete (they never reach the app; arrows and letters do), so this is the part a test can see.
  func testEscapeIsAKeyOfTheViewerInFront() async throws {
    await opened(try photo)
    await until("first responder") { viewer.isFirstResponder }
    XCTAssertTrue(viewer.view.window?.isKeyWindow == true)
    let escape = try XCTUnwrap(viewer.keyCommands?.first { $0.input == UIKeyCommand.inputEscape })
    XCTAssertEqual(escape.action, #selector(ViewerController.escapeKey))
    XCTAssertTrue(escape.wantsPriorityOverSystemBehavior)
  }

  func testOfflineWhatNeedsTheServerIsDisabledAndAPhotoThatIsNotHereSaysSo() async throws {
    withActions { $0.offline = true }
    viewing.services.isOffline = { true }
    viewing.state.withLock { $0.offline = true }
    let key = try first { !$0.video && !$0.motion }
    var remote = key
    for i in 0..<timeline.index.size {
      let row = try await viewing.row(timeline.index.key(i))
      if row?.ref.device == nil, row?.isVideo == false {
        remote = timeline.index.key(i)
        break
      }
    }
    await opened(remote)
    await until("the note") { viewer.page?.missing == .notHere }
    let heart = try XCTUnwrap(viewer.chrome.button(.favorite) as? UIButton)
    XCTAssertFalse(heart.isEnabled)
    XCTAssertEqual((viewer.chrome.button(.action(.share)) as? UIButton)?.isEnabled, true)
  }
}
