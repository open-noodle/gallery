import Foundation

/// What a session of bursts or duplicates shows.
public struct CleanupSeriesState: Sendable {
  public let queue: CleanupQueue
  public internal(set) var load = CleanupLoad.loading
  /// All that are loaded, decided or not.
  public internal(set) var series: [CleanupSeries] = []
  public internal(set) var marks = CleanupSeriesMarks()
  public internal(set) var restoredMarks = false
  public internal(set) var hasMore = false
  public internal(set) var loadingMore = false
  public internal(set) var applying: CleanupProgress?
  /// This user may not see duplicates: their card goes, and they are not asked for again.
  public internal(set) var isForbidden = false

  var isDuplicates: Bool { queue == .duplicates }

  /// "Stack instead" or "Not duplicates" is on.
  public func isInstead(_ s: CleanupSeries) -> Bool { marks.instead.contains(s.id) }
  public func isKept(_ s: CleanupSeries, _ photo: String) -> Bool { marks.isKept(s, photo) }
  /// As the card shows it: a stack or a dismissal keeps them all.
  public func showsKept(_ s: CleanupSeries, _ photo: String) -> Bool { isInstead(s) || isKept(s, photo) }

  /// Once applied.
  public func willKeep(_ s: CleanupSeries, _ photo: String) -> Bool {
    switch marks.decision(s.id) {
    case .stack, .dismiss: true
    case .asSet, .skip, nil: isKept(s, photo)
    }
  }

  public func outcome(_ s: CleanupSeries) -> CleanupOutcome {
    let count = s.assets.count
    if isInstead(s) { return CleanupOutcome(kind: isDuplicates ? .dismiss : .stack, keep: count, trash: 0) }
    let keep = s.assets.count { isKept(s, $0.id) }
    return CleanupOutcome(
      kind: keep == count ? .keepAll : keep > 0 ? .keepTrash : isDuplicates ? .refused : .trashAll, keep: keep,
      trash: count - keep
    )
  }

  /// What applying the selection would record, nil when that is refused.
  public func decision(for s: CleanupSeries) -> CleanupDecision? {
    switch outcome(s).kind {
    case .refused: nil
    case .stack: .stack
    case .dismiss: .dismiss
    case .keepTrash, .keepAll, .trashAll: .asSet
    }
  }

  public func isPending(_ s: CleanupSeries) -> Bool { marks.decision(s.id)?.isPending ?? false }
  /// The deck: nothing decided, not even skipped.
  public var undecided: [CleanupSeries] { series.filter { marks.decision($0.id) == nil } }
  public var decided: Int { series.count - undecided.count }
  public var pendingCount: Int { series.count(where: isPending) }
}

/// One session of bursts or duplicates: as `CleanupSession`, with whole series decided, skipped or stepped back through.
@MainActor
public final class CleanupSeriesSession {
  public private(set) var state: CleanupSeriesState { didSet { onChange?(state) } }
  public var onChange: ((CleanupSeriesState) -> Void)?

  private let server: any CleanupServer
  private let store: any CleanupStore
  private let key: String
  private let pageSize: Int
  private let trashEnabled: () -> Bool
  private var cursor: String?
  private var round = 0
  private var page: Task<Void, Never>?
  private var saving: Task<Void, Never>?
  private var beforeApply: [CleanupSeries] = []

  public init(
    _ queue: CleanupQueue, user: String, server: any CleanupServer, store: any CleanupStore,
    pageSize: Int = CleanupLimits.pageSize,
    trashEnabled: @escaping () -> Bool
  ) {
    self.server = server
    self.store = store
    self.pageSize = pageSize
    self.trashEnabled = trashEnabled
    key = CleanupStoreKey.queue(user: user, queue)
    state = CleanupSeriesState(queue: queue)
  }

  // MARK: Loading

  public func load() async {
    round += 1
    let started = round
    cursor = nil
    page = nil
    state.load = .loading
    do {
      if state.isDuplicates {
        state.series = try await server.duplicates()
      } else {
        state.series = []
        state.hasMore = true
        try await fetchPage()
      }
    } catch {
      guard started == round else { return }
      if case AppError.forbidden = error, state.isDuplicates { state.isForbidden = true }
      state.load = .failed(appError(error))
      return
    }
    guard started == round else { return }
    await saving?.value
    if var saved = await store.load(key).map({ CleanupSeriesMarks(saved: $0) }), !saved.isEmpty {
      var pages = 1
      while pages < CleanupLimits.maxRestorePages, state.hasMore, !Set(saved.decidedIds).isSubset(of: state.series.map(\.id)) {
        pages += 1
        guard (try? await fetchPage()) != nil, started == round else { break }
      }
      guard started == round else { return }
      saved.keep(onlySeries: Set(state.series.map(\.id)), photos: Set(state.series.flatMap(\.assets).map(\.id)))
      state.marks = saved
      save()
    }
    state.load = .ready
    state.restoredMarks = !state.marks.isEmpty
    loadMoreIfNeeded()
  }

  private func fetchPage() async throws {
    let started = round
    state.loadingMore = true
    do {
      let next = try await server.page(state.queue, after: cursor, limit: pageSize, CleanupFilters(state.queue))
      guard started == round else { throw CancellationError() }
      let have = Set(state.series.map(\.id))
      cursor = next.next
      state.series += next.groups.filter { !have.contains($0.id) }
      state.hasMore = next.next != nil
      state.loadingMore = false
    } catch {
      if started == round { state.loadingMore = false }
      throw error
    }
  }

  public func loadMore() async {
    if page == nil, !state.isDuplicates, state.hasMore, !state.loadingMore { startPage() }
    await page?.value
  }

  private func startPage() {
    let started = round
    page = Task {
      try? await fetchPage()
      if started == round { page = nil }
    }
  }

  private func loadMoreIfNeeded() {
    guard page == nil, !state.isDuplicates, state.load.isReady, state.hasMore, !state.loadingMore,
          state.undecided.count <= CleanupLimits.prefetchRemaining else { return }
    startPage()
  }

  private func save() {
    let data = state.marks.saved, before = saving, store = store, key = key
    saving = Task {
      await before?.value
      await store.save(key, data)
    }
  }

  public func settled() async {
    while let page { await page.value }
    await saving?.value
  }

  // MARK: Marks

  private func change(_ change: (inout CleanupSeriesMarks) -> Void) {
    change(&state.marks)
    save()
    loadMoreIfNeeded()
  }

  private func find(_ id: String) -> CleanupSeries? { state.series.first { $0.id == id } }

  /// Changes what is selected. A series already decided is decided as it now stands, or no longer when that is refused, so
  /// what is pending is always what its button says.
  private func select(_ series: CleanupSeries?, _ change: (inout CleanupSeriesMarks, CleanupSeries) -> Void) {
    guard let series else { return }
    change(&state.marks, series)
    if state.isPending(series) { state.marks.redecide(series.id, state.decision(for: series)) }
    save()
    loadMoreIfNeeded()
  }

  public func flip(_ id: String, _ photo: String) { select(find(id)) { $0.flip($1, photo) } }
  public func pick(_ id: String, _ pick: CleanupPick) { select(find(id)) { $0.pick($1, pick) } }

  public func set(_ photo: String, keep: Bool) {
    select(state.series.first { $0.assets.contains { $0.id == photo } }) { $0.set($1, photo, keep: keep) }
  }

  /// The button, or a swipe right. False when refused.
  @discardableResult public func decide(_ id: String) -> Bool {
    guard let series = find(id), let decision = state.decision(for: series) else { return false }
    change { $0.decide(id, decision) }
    return true
  }

  /// A burst swiped up. Duplicates have no such swipe.
  @discardableResult public func stack(_ id: String) -> Bool {
    guard !state.isDuplicates, find(id) != nil else { return false }
    change { $0.stack(id) }
    return true
  }

  public func skip(_ id: String) { if find(id) != nil { change { $0.decide(id, .skip) } } }

  /// Every loaded series with nothing pending, as the server suggests.
  public func keepSuggestedForAll() {
    let open = state.series.filter { !state.isPending($0) }
    change { $0.decideAsSuggested(open) }
  }

  public func undo() {
    guard state.marks.canUndo else { return }
    change { $0.undo() }
  }

  public func discard() {
    change { $0.clear() }
    state.restoredMarks = false
  }

  // MARK: Applying

  public func apply(_ confirm: CleanupConfirm? = nil) async -> CleanupApplied {
    guard state.applying == nil else { return CleanupApplied(status: .cancelled) }
    let decided = state.series.filter(state.isPending), before = state.series
    func photos(_ s: CleanupSeries, kept: Bool) -> [String] { s.assets.map(\.id).filter { state.willKeep(s, $0) == kept } }
    func with(_ decision: CleanupDecision) -> [CleanupSeries] { decided.filter { state.marks.decision($0.id) == decision } }
    let asSet = with(.asSet), stacks = with(.stack), dismissed = with(.dismiss)
    let trash = asSet.flatMap { photos($0, kept: false) }, keep = asSet.flatMap { photos($0, kept: true) }
    let resolves = asSet.map {
      (series: $0, request: CleanupResolve(group: $0.id, keep: photos($0, kept: true), trash: photos($0, kept: false)))
    }
    let commits =
      state.isDuplicates ? [] : CleanupCommit.requests(.bursts, trash: trash, favorite: [], keep: keep, completeMonthDay: nil)
    let batches = state.isDuplicates ? chunked(resolves, CleanupLimits.resolveBatch) : []

    state.applying = CleanupProgress(done: 0, total: 0)
    defer { state.applying = nil }
    if let refused = await server.refusal(trash, trashEnabled: trashEnabled(), confirm) { return refused }

    var result = CleanupApplied(status: .applied)
    result.progress = CleanupProgress(done: 0, total: commits.count + stacks.count + batches.count + dismissed.count)
    var done: Set<String> = []
    func step() {
      result.progress = CleanupProgress(done: result.progress.done + 1, total: result.progress.total)
      state.applying = result.progress
    }
    func finish(_ series: CleanupSeries, kept: Int) {
      done.insert(series.id)
      result.ids.formUnion(series.assets.map(\.id))
      result.kept += kept
    }
    state.applying = result.progress
    do {
      for request in commits {
        let answer = try await server.commit(request)
        result.trashed += answer.trashed
        result.skipped += answer.skipped
        result.kept += answer.kept
        result.ids.formUnion(request.ids)
        // A series spread over two requests is done with the second.
        for series in asSet where series.assets.allSatisfy({ result.ids.contains($0.id) }) { done.insert(series.id) }
        step()
      }
      for series in stacks {
        try await server.stack(series.stackOrder)
        finish(series, kept: series.assets.count)
        step()
      }
      for batch in batches {
        let answer = await resolve(batch.map(\.request))
        for (series, request) in batch {
          if answer.resolved.contains(series.id) {
            result.trashed += request.trash
            finish(series, kept: request.keep.count)
          } else if answer.gone.contains(series.id) {
            // Another device may have decided it, and Undo is for what this one trashed.
            finish(series, kept: 0)
          }
        }
        step()
        if let failure = answer.failure { throw failure }
      }
      for series in dismissed {
        try await server.dismiss(series.id)
        finish(series, kept: series.assets.count)
        step()
      }
    } catch {
      result.status = .failed
      result.error = appError(error)
    }

    beforeApply = before
    state.marks.settle(before.filter { done.contains($0.id) })
    state.series.removeAll { done.contains($0.id) }
    save()
    loadMoreIfNeeded()
    result.canUndoTrash = trashEnabled() && !result.trashed.isEmpty
    return result
  }

  /// What became of a request's groups. `gone`: the server has them no more, without having said that it resolved them now.
  private struct Resolved {
    var resolved: Set<String> = []
    var gone: Set<String> = []
    var failure: (any Error)?
  }

  /// Sends `batch`. When not all of it is answered as resolved, the server's list says which groups are done all the same:
  /// it works through a request to the end after the answer is lost, and a group may have been resolved elsewhere. An older
  /// server refuses a whole request that names one of those, so what is left is then sent once more.
  private func resolve(_ batch: [CleanupResolve]) async -> Resolved {
    var answer = Resolved()
    do { answer.resolved = try await server.resolve(batch) } catch { answer.failure = error }
    let open = batch.filter { !answer.resolved.contains($0.group) }
    guard !open.isEmpty else { return answer }
    let refused = if case AppError.validation? = answer.failure { true } else { false }
    answer.failure = answer.failure ?? AppError.validation(nil)
    guard let listed = try? await server.duplicates() else { return answer }
    let ids = Set(listed.map(\.id)), left = open.filter { ids.contains($0.group) }
    answer.gone = Set(open.map(\.group)).subtracting(ids)
    if left.isEmpty {
      answer.failure = nil
    } else if refused, !answer.gone.isEmpty {
      let again = await resolve(left)
      answer.resolved = again.resolved
      answer.gone.formUnion(again.gone)
      answer.failure = again.failure
    }
    return answer
  }

  /// A burst comes back with the photos that did, while there are two: those kept stay decided. Duplicates come back only
  /// when the server finds them again.
  @discardableResult public func restore(_ applied: CleanupApplied) async throws -> Set<String> {
    let back = try await server.undoTrash(applied)
    guard !back.isEmpty, !state.isDuplicates else { return back }
    let known = Set(beforeApply.map(\.id))
    state.series = beforeApply.compactMap { find($0.id) ?? $0.only(back) } + state.series.filter { !known.contains($0.id) }
    return back
  }
}
