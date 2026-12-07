import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// One source's results as a grid shows them. Reads only while `run` does.
@MainActor @Observable
public final class SearchResults {
  public enum State: Equatable, Sendable { case loading, ready, failed }

  public private(set) var state = State.loading
  public private(set) var index = TimelineIndex.empty
  public private(set) var answer = SearchAnswer()
  /// Some of the answer was shown: until then the grid shows what was there before.
  public private(set) var hasAnswer = false
  /// A list to show. `isOther`: the first of this source, which is another list than whatever the grid showed.
  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public let source: SearchTimeline

  public init(_ source: SearchTimeline) { self.source = source }

  public func retry() { source.refresh() }

  /// The grid's top stands at this position.
  public func reach(_ position: Int) { source.reach(position) }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.source.answer.values() { await self.set(now) } }
      group.addTask { await self.read() }
      await group.next()
      group.cancelAll()
    }
  }

  private func set(_ answer: SearchAnswer) { if self.answer != answer { self.answer = answer } }

  private func read() async {
    var isFirst = true
    for await now in source.states() {
      switch now {
      case .loading: state = .loading
      case .failed: state = .failed
      case let .ready(snapshot):
        if state == .ready, snapshot === index.snapshot { continue }
        let old = index
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        state = .ready
        hasAnswer = true
        index = next
        onIndex(next, isFirst)
        isFirst = false
      }
    }
  }
}
