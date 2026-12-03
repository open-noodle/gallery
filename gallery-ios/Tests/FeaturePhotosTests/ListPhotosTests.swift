import CoreAPI
import CoreModel
@testable import FeaturePhotos
import Foundation
import Synchronization
import Testing
import UITimeline

private final class Source: TimelineSource {
  let scope = TimelineScope.main(.both)
  let put = Mutex<AsyncStream<TimelineState>.Continuation?>(nil)
  let refreshed = Mutex(0)

  func states() -> AsyncStream<TimelineState> {
    let (stream, put) = AsyncStream.makeStream(of: TimelineState.self)
    self.put.withLock { $0 = put }
    return stream
  }

  func send(_ state: TimelineState) { _ = put.withLock { $0 }?.yield(state) }
  func refresh() { refreshed.withLock { $0 += 1 } }
}

private func snapshot(_ keys: Int64...) -> IndexSnapshot {
  IndexSnapshot(
    version: Int64(keys.count), keysLow: keys, days: keys.map { _ in 20_000 }, colors: keys.map { _ in 0 }, flags: keys.map { _ in 0 },
    sectionStarts: keys.isEmpty ? [] : [0]
  )
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct ListPhotosTests {
  private func until(_ done: () -> Bool) async { for _ in 0..<3_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

  @Test func itShowsWhatTheListHoldsAndTakesNothingOfTheAccountBefore() async {
    let source = Source(), photos = ListPhotos(source)
    var shown: [(Int, Bool)] = []
    photos.onIndex = { index, isOther in shown.append((index.size, isOther)) }
    let task = Task { await photos.run() }
    await until { source.put.withLock { $0 } != nil }
    #expect(photos.state == .loading && !photos.isEmpty)
    source.send(.ready(snapshot(1, 2, 3)))
    await until { photos.state == .ready }
    #expect(photos.index.size == 3 && shown.map(\.0) == [3] && shown[0].1)
    // Another account: what was there goes before anything is read.
    source.send(.loading)
    await until { photos.state == .loading }
    #expect(photos.index.size == 0 && shown.map(\.0) == [3, 0])
    source.send(.ready(snapshot()))
    await until { photos.state == .ready }
    #expect(photos.isEmpty)
    source.send(.failed)
    await until { photos.state == .failed }
    photos.retry()
    #expect(source.refreshed.withLock { $0 } == 1)
    task.cancel()
  }
}
