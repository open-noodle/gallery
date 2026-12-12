import CoreAPI
import CoreModel
@testable import FeatureActions
@testable import GalleryBench
import GalleryImages
import GalleryStrings
import Synchronization
@testable @_spi(Bench) import UITimeline
import UIDesign
import UIMotion
import XCTest

/// What a selection's actions do to the grid, with what its layers really show (16.1, 16.3, spec 5).
@MainActor final class ActionTests: GridCase {
  private final class Server: AssetMutations {
    let answer = Mutex<MutationResult?>(nil)
    func start(_ mutation: Mutation) -> Task<MutationResult, Never> {
      Task {
        while true {
          if let answer = answer.withLock({ $0 }) { return answer }
          try? await Task.sleep(for: .milliseconds(5))
        }
      }
    }
  }

  private struct Library: SelectionLibrary {
    func rows(of keys: [RowKey]) async throws -> [ViewerRow] {
      keys.compactMap { key in
        guard let ref = AssetRef(row: key, remote: RemoteId(high: 1, low: UInt64(bitPattern: key.low))) else { return nil }
        var row = ViewerRow(ref: ref, createdAt: 0)
        row.owner = RemoteId(high: 9, low: 9)
        return row
      }
    }

    func rowChanges() -> AsyncThrowingStream<Void, any Error> { AsyncThrowingStream { $0.yield(()) } }
  }

  private struct Nothing: ShareFiles {
    func prepare(_: [ViewerRow], _: ShareQuality, progress _: @escaping @Sendable (Double) -> Void) async throws -> [SharedFile] { [] }
    func discard(_: [SharedFile]) {}
    func sweep() {}
  }

  private var model: TimelineModel!
  private var selection: SelectionModel!
  private let server = Server(), flights = Flights(), toasts = Toasts()

  override func setUp() async throws {
    try await super.setUp()
    let strings = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))
    model = TimelineModel(Thumbs(GridCase.source), details: details, strings: strings)
    model.update(GridCase.first)
    model.attach(grid)
    var ports = ActionPorts(library: Library(), mutations: server, share: Nothing(), downloads: BenchDownloads.make())
    ports.user = { RemoteId(high: 9, low: 9) }
    ports.capabilities = { Capabilities([.trash], loaded: true) }
    let actions = PhotoActions(ports, toasts: toasts, strings: strings)
    selection = SelectionModel(model, actions, flights, place: ActionPlace(.photos))
    model.onVanished = { [weak self] in self?.selection.vanished($0) }
    let overlay = UIView(frame: window.bounds)
    overlay.isUserInteractionEnabled = false
    window.addSubview(overlay)
    flights.overlay = overlay
    for item in ["share", "favorite", "archive", "delete", "more"] { flights.buttons[item] = CGPoint(x: 200, y: 700) }
    await settle(2)
  }

  private func keys(_ n: Int) -> [RowKey] { (0..<n).map { grid.index.key(grid.topPosition + 9 + $0) } }

  private func choose(_ keys: [RowKey]) async {
    for key in keys { grid.select(key) }
    for _ in 0..<200 where selection.facts.known(Set(keys)) == nil || !selection.facts.isRead { await wait(0.01) }
    XCTAssertEqual(model.selected, keys.count)
  }

  private func hidden(_ key: RowKey) -> Bool { grid.levels[grid.settled]?.tiles.values.first { $0.key == key }?.isHidden ?? false }

  private func without(_ keys: [RowKey]) -> TimelineIndex {
    let s = grid.index.snapshot, gone = Set(keys)
    let kept = (0..<s.count).filter { !gone.contains(s.key($0)) }
    return TimelineIndex(IndexSnapshot(
      version: 99, keysHigh: s.keysHigh.map { high in kept.map { high[$0] } }, keysLow: kept.map { s.keysLow[$0] },
      days: kept.map { s.days[$0] }, colors: kept.map { s.colors[$0] }, flags: kept.map { s.flags[$0] }), after: grid.index)
  }

  private func ids(_ keys: [RowKey]) -> [RemoteId] { keys.map { RemoteId(high: 1, low: UInt64(bitPattern: $0.low)) } }

  func testTheFlightStartsInTheFrameOfTheTapAndTheBarStays() async {
    let chosen = keys(3)
    await choose(chosen)
    selection.perform(.action(.delete))
    for _ in 0..<40 where flights.overlay?.layer.sublayers?.count != 3 { await wait(0.005) }
    XCTAssertEqual(flights.overlay?.layer.sublayers?.count, 3)
    XCTAssertTrue(chosen.allSatisfy(hidden), "their places are empty")
    XCTAssertTrue(grid.chosen.isEmpty && model.selecting && model.isFlying && model.selected == 0)
    XCTAssertNil(toasts.current, "the server has not answered")
    for _ in 0..<200 where model.isFlying { await wait(0.01) }
    XCTAssertFalse(model.selecting)
    XCTAssertTrue(chosen.allSatisfy(hidden), "still")
    server.answer.withLock { $0 = MutationResult(done: ids(chosen), undo: .restore(ids(chosen))) }
    for _ in 0..<200 where toasts.current == nil { await wait(0.01) }
    XCTAssertEqual(toasts.current?.text, "3 moved to trash")
    model.update(without(chosen))
    await wait(0.6)
    XCTAssertTrue(chosen.allSatisfy { grid.index.find($0) == nil })
    XCTAssertFalse(grid.veils, "nothing is left out of sight")
  }

  /// A fast server: the list closes up when they have landed, as in the prototype.
  func testTheListWaitsForTheFlight() async {
    let chosen = keys(2)
    await choose(chosen)
    server.answer.withLock { $0 = MutationResult(done: ids(chosen)) }
    selection.perform(.action(.archive))
    for _ in 0..<40 where !model.isFlying { await wait(0.005) }
    let first = without([chosen[0]]), second = without(chosen)
    model.update(first)
    model.update(second)
    XCTAssertNotNil(model.index.find(chosen[0]))
    for _ in 0..<200 where model.isFlying { await wait(0.01) }
    XCTAssertTrue(model.index === second && grid.index === second, "the newest of what came")
  }

  func testARefusalBringsThemBackWithAPop() async {
    let chosen = keys(3)
    await choose(chosen)
    selection.perform(.action(.delete))
    for _ in 0..<200 where !hidden(chosen[0]) { await wait(0.005) }
    let refused = ids([chosen[2]])
    server.answer.withLock {
      $0 = MutationResult(done: ids([chosen[0], chosen[1]]), failed: [refused[0]: .forbidden], error: .forbidden)
    }
    for _ in 0..<300 where hidden(chosen[2]) { await wait(0.005) }
    XCTAssertFalse(hidden(chosen[2]))
    XCTAssertEqual(toasts.current?.text, "2 moved to trash. 1 photo could not be changed")
    XCTAssertTrue(hidden(chosen[0]) && hidden(chosen[1]), "these went")
    model.update(without([chosen[0], chosen[1]]))
    await wait(0.5)
    XCTAssertFalse(grid.veils)
  }

  func testAPhotoTheListKeepsIsShownAgain() async {
    let chosen = keys(1)
    await choose(chosen)
    server.answer.withLock { $0 = MutationResult(done: ids(chosen)) }
    selection.perform(.action(.archive))
    for _ in 0..<200 where !hidden(chosen[0]) { await wait(0.005) }
    for _ in 0..<500 where hidden(chosen[0]) { await wait(0.01) }
    XCTAssertFalse(hidden(chosen[0]), "it is not left out of sight for ever")
  }

  func testReducedMotionMovesNothingAndTheWordsAreTheSame() async {
    GridView.motion = MotionPolicy(reduced: true)
    let chosen = keys(2)
    await choose(chosen)
    server.answer.withLock { $0 = MutationResult(done: ids(chosen), undo: .restore(ids(chosen))) }
    selection.perform(.action(.delete))
    for _ in 0..<200 where toasts.current == nil { await wait(0.005) }
    XCTAssertEqual(flights.overlay?.layer.sublayers?.count ?? 0, 0)
    XCTAssertEqual(toasts.current?.text, "2 moved to trash")
  }

  /// Liked photos stay where they are and stay selected; the heart is what it will be until the server says otherwise.
  func testAFavoriteStaysSelectedAndARefusedOneIsTakenBack() async {
    let chosen = keys(2)
    await choose(chosen)
    selection.perform(.action(.favorite))
    XCTAssertEqual(selection.pendingHeart, true)
    XCTAssertEqual(grid.chosen, Set(chosen))
    server.answer.withLock { $0 = MutationResult(failed: [ids(chosen)[0]: .unreachable, ids(chosen)[1]: .unreachable], error: .unreachable) }
    for _ in 0..<200 where selection.pendingHeart != nil { await wait(0.005) }
    XCTAssertNil(selection.pendingHeart)
    XCTAssertEqual(toasts.current?.text, "The server cannot be reached. Nothing was changed.")
    XCTAssertEqual(grid.chosen, Set(chosen))
  }

  func testSelectedPhotosThatVanishAreTold() async {
    let chosen = keys(3)
    await choose(chosen)
    model.update(without([chosen[1]]))
    for _ in 0..<200 where toasts.current == nil { await wait(0.005) }
    XCTAssertEqual(toasts.current?.text, "1 selected photo is no longer here")
    XCTAssertEqual(model.selected, 2)
  }

  func testVoiceOverHasTheActionsOnATile() {
    let names = selection.tileActions(keys(1)[0]).map(\.name)
    XCTAssertEqual(names, ["Share", "Favorite", "Archive", "Trash"])
  }
}
