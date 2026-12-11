import Foundation

/// The rewind of one date, or a queue of photos.
public enum CleanupTarget: Hashable, Sendable {
  case rewind(monthDay: Int)
  case queue(CleanupQueue)

  public var queue: CleanupQueue {
    switch self {
    case .rewind: .rewind
    case let .queue(queue): queue
    }
  }

  var monthDay: Int? { if case let .rewind(day) = self { day } else { nil } }
}

public enum CleanupLoad: Sendable {
  case loading, ready
  case failed(AppError)
  public var isReady: Bool { if case .ready = self { true } else { false } }
}

/// What a session shows. The same shape for the rewind and the queues, so they share a screen.
public struct CleanupState: Sendable {
  public struct Year: Hashable, Sendable {
    public let year: Int
    /// All photos of it, decided ones too.
    public let count: Int
    public let assets: [CleanupAsset]
  }

  public let target: CleanupTarget
  public internal(set) var load = CleanupLoad.loading
  /// Photos to decide, in deck order: the rewind's years newest first, or the pages so far.
  public internal(set) var assets: [CleanupAsset] = []
  /// Rewind: the same by year.
  public internal(set) var years: [Year] = []
  /// Rewind: decided on an earlier visit, or applied in this one.
  public internal(set) var alreadyDone = 0
  public internal(set) var marks = CleanupMarks()
  /// Marks were found on the device.
  public internal(set) var restoredMarks = false
  public internal(set) var hasMore = false
  public internal(set) var loadingMore = false
  public internal(set) var pagingError: AppError?
  public internal(set) var applying: CleanupProgress?
  public internal(set) var filters: CleanupFilters?

  public var undecided: [CleanupAsset] { assets.filter { marks[$0.id] == nil } }
  /// "16 of 42"
  public var decided: Int { alreadyDone + assets.count { marks[$0.id] != nil } }
  public var total: Int { alreadyDone + assets.count }
}

/// One cleanup session: loads the photos, collects marks on this device, keeps them saved, and applies them when asked.
@MainActor
public final class CleanupSession {
  public private(set) var state: CleanupState { didSet { onChange?(state) } }
  public var onChange: ((CleanupState) -> Void)?
  /// A day was finished: the calendar is worth reading again.
  public var onDayCompleted: (() -> Void)?

  private let server: any CleanupServer
  private let store: any CleanupStore
  private let key: String
  private let pageSize: Int
  /// Read when committing.
  private let trashEnabled: () -> Bool
  private var yearOf: [String: Int] = [:]
  private var yearList: [CleanupYear] = []
  private var cursor: String?
  /// A page of an older round is dropped when it arrives.
  private var round = 0
  private var page: Task<Void, Never>?
  private var saving: Task<Void, Never>?
  private var loading: Task<Void, Never>?
  /// Deck order before the last apply, so photos that are restored find their place.
  private var beforeApply: [CleanupAsset] = []

  public init(
    _ target: CleanupTarget, user: String, server: any CleanupServer, store: any CleanupStore, filters: CleanupFilters? = nil,
    pageSize: Int = CleanupLimits.pageSize, trashEnabled: @escaping () -> Bool
  ) {
    self.server = server
    self.store = store
    self.pageSize = pageSize
    self.trashEnabled = trashEnabled
    key =
      target.monthDay.map { CleanupStoreKey.rewind(user: user, monthDay: $0) } ?? CleanupStoreKey.queue(user: user, target.queue)
    state = CleanupState(target: target)
    state.filters = target.queue.isPaged ? filters ?? CleanupFilters(target.queue) : nil
  }

  private var isRewind: Bool { state.target.monthDay != nil }

  // MARK: Loading

  /// Loads, also again after a failure.
  public func load() async {
    state.load = .loading
    let task = Task { isRewind ? await loadRewind() : await loadQueue() }
    loading = task
    await task.value
  }

  private func loadRewind() async {
    guard let day = state.target.monthDay else { return }
    round += 1
    let started = round
    do {
      let years = try await server.years(day)
      let photos = try await Self.photos(day, years, server)
      yearList = years
      yearOf = [:]
      var done = 0
      var open: [CleanupAsset] = []
      for year in years {
        for asset in photos[year.year] ?? [] {
          if asset.kept {
            done += 1
          } else {
            yearOf[asset.id] = year.year
            open.append(asset)
          }
        }
      }
      let restored = await savedMarks().map { saved in
        var marks = saved
        marks.keep { yearOf[$0] != nil }
        return marks
      }
      guard started == round else { return }
      state.assets = open
      state.years = byYear(open)
      state.alreadyDone = done
      if let restored {
        state.marks = restored
        state.restoredMarks = !restored.isEmpty
        if restored.isEmpty { save() }
      }
      state.load = .ready
    } catch {
      if started == round { state.load = .failed(appError(error)) }
    }
  }

  /// The years' photos, asked for side by side.
  private nonisolated static func photos(
    _ day: Int, _ years: [CleanupYear], _ server: any CleanupServer
  ) async throws -> [Int: [CleanupAsset]] {
    try await withThrowingTaskGroup(of: (Int, [CleanupAsset]).self) { group in
      for year in years { group.addTask { (year.year, try await server.photos(day, year: year.year)) } }
      var found: [Int: [CleanupAsset]] = [:]
      for try await (year, photos) in group { found[year] = photos }
      return found
    }
  }

  private func byYear(_ assets: [CleanupAsset]) -> [CleanupState.Year] {
    guard isRewind else { return [] }
    return yearList.map { year in
      CleanupState.Year(year: year.year, count: year.count, assets: assets.filter { yearOf[$0.id] == year.year })
    }
  }

  private func startOver() {
    round += 1
    cursor = nil
    page = nil
    state.assets = []
    state.hasMore = true
    state.loadingMore = false
    state.pagingError = nil
  }

  private func loadQueue() async {
    startOver()
    let started = round
    guard await fetchPage(isFirst: true), started == round else { return }
    // Saved marks may be for photos deeper in the queue: read on until they are all there.
    if var saved = await savedMarks() {
      var pages = 1
      while pages < CleanupLimits.maxRestorePages, state.hasMore, !Set(saved.ids).isSubset(of: state.assets.map(\.id)) {
        pages += 1
        guard await fetchPage(isFirst: false), started == round else { break }
      }
      guard started == round else { return }
      let present = Set(state.assets.map(\.id))
      saved.keep(only: present.contains)
      state.marks = saved
      save()
    }
    state.load = .ready
    state.restoredMarks = !state.marks.isEmpty
    loadMoreIfNeeded()
  }

  /// A first page that fails is the session's failure, a later one leaves the cards that are there.
  private func fetchPage(isFirst: Bool) async -> Bool {
    let started = round
    state.loadingMore = true
    state.pagingError = nil
    do {
      let next = try await server.page(
        state.target.queue, after: cursor, limit: pageSize, state.filters ?? CleanupFilters(state.target.queue)
      )
      guard started == round else { return false }
      let have = Set(state.assets.map(\.id))
      cursor = next.next
      state.assets += next.items.filter { !have.contains($0.id) }
      state.hasMore = next.next != nil
      state.loadingMore = false
      return true
    } catch {
      guard started == round else { return false }
      state.loadingMore = false
      if isFirst { state.load = .failed(appError(error)) } else { state.pagingError = appError(error) }
      return false
    }
  }

  /// The next page; while one is on its way, waits for that. Never throws: see `pagingError`.
  public func loadMore() async {
    if page == nil, !isRewind, state.hasMore, !state.loadingMore { startPage() }
    await page?.value
  }

  private func startPage() {
    let started = round
    page = Task {
      _ = await fetchPage(isFirst: false)
      guard started == round else { return }
      page = nil
      // A short page can leave the deck nearly empty.
      loadMoreIfNeeded()
    }
  }

  private func loadMoreIfNeeded() {
    guard page == nil, !isRewind, state.load.isReady, state.hasMore, !state.loadingMore, state.pagingError == nil,
          state.undecided.count <= CleanupLimits.prefetchRemaining else { return }
    startPage()
  }

  /// Other filters page from the start. Marks stay.
  public func setFilters(_ filters: CleanupFilters) async {
    state.filters = filters
    state.load = .loading
    startOver()
    guard await fetchPage(isFirst: true) else { return }
    state.load = .ready
    loadMoreIfNeeded()
  }

  // MARK: Marks

  private func changeMarks(_ change: (inout CleanupMarks) -> Void) {
    var marks = state.marks
    change(&marks)
    guard marks != state.marks else { return }
    state.marks = marks
    save()
    loadMoreIfNeeded()
  }

  public func mark(_ id: String, _ mark: CleanupMark) { changeMarks { $0.mark(id, mark) } }
  public func mark(_ ids: [String], _ mark: CleanupMark) { changeMarks { $0.mark(ids, mark) } }
  public func cycle(_ id: String) { changeMarks { $0.cycle(id) } }
  public func undo() { changeMarks { $0.undo() } }

  /// Without a mark yet, of one year or of all.
  public func untouched(year: Int? = nil) -> [String] {
    state.undecided.map(\.id).filter { year == nil || yearOf[$0] == year }
  }

  public func keepTheRest(year: Int? = nil) { mark(untouched(year: year), .keep) }

  public func discard() {
    state.marks.clear()
    state.restoredMarks = false
    save()
  }

  private func savedMarks() async -> CleanupMarks? {
    await saving?.value
    guard let marks = await store.load(key).map({ CleanupMarks(saved: $0) }), !marks.isEmpty else { return nil }
    return marks
  }

  /// One write after the other, in the order they were asked for.
  private func save() {
    let data = state.marks.saved, before = saving, store = store, key = key
    saving = Task {
      await before?.value
      await store.save(key, data)
    }
  }

  /// Done when nothing is loading or being written.
  public func settled() async {
    await loading?.value
    while let page { await page.value }
    await saving?.value
  }

  // MARK: Applying

  /// Commits and stops; a rewind's day stays open. Keeps and favorites are sent too, so every device skips them next time.
  public func applyAndStop(_ confirm: CleanupConfirm? = nil) async -> CleanupApplied {
    await apply(completing: nil, keepTheRest: false, confirm)
  }

  /// Rewind: commits, and the day is reviewed.
  public func finishDay(keepTheRest: Bool = false, _ confirm: CleanupConfirm? = nil) async -> CleanupApplied {
    await apply(completing: state.target.monthDay, keepTheRest: keepTheRest, confirm)
  }

  private func apply(completing day: Int?, keepTheRest: Bool, _ confirm: CleanupConfirm?) async -> CleanupApplied {
    guard state.applying == nil else { return CleanupApplied(status: .cancelled) }
    let marks = state.marks, order = state.assets
    let keep = marks.ids(.keep) + (keepTheRest ? untouched() : []), trash = marks.ids(.trash)
    state.applying = CleanupProgress(done: 0, total: 0)
    defer { state.applying = nil }
    if let refused = await server.refusal(trash, trashEnabled: trashEnabled(), confirm) { return refused }

    let requests = CleanupCommit.requests(
      state.target.queue, trash: trash, favorite: marks.ids(.favorite), keep: keep, completeMonthDay: day
    )
    var result = CleanupApplied(status: .applied, progress: CleanupProgress(done: 0, total: requests.count))
    state.applying = result.progress
    do {
      for request in requests {
        let answer = try await server.commit(request)
        result.trashed += answer.trashed
        result.skipped += answer.skipped
        result.favorited += answer.favorited
        result.kept += answer.kept
        result.ids.formUnion(request.ids)
        result.dayCompleted = request.completeMonthDay != nil
        result.progress = CleanupProgress(done: result.progress.done + 1, total: requests.count)
        // On the server now: a second try must not send it again.
        state.marks.settle(Set(request.ids))
        state.applying = result.progress
      }
    } catch {
      result.status = .failed
      result.error = appError(error)
    }
    save()
    result.canUndoTrash = trashEnabled() && !result.trashed.isEmpty

    let applied = result.ids, skipped = Set(result.skipped.map(\.id))
    beforeApply = order
    state.assets.removeAll { applied.contains($0.id) }
    if isRewind {
      state.alreadyDone += applied.count { marks[$0] != .trash && !skipped.contains($0) }
      state.years = byYear(state.assets)
    }
    if result.dayCompleted { onDayCompleted?() }
    loadMoreIfNeeded()
    return result
  }

  /// Takes what was trashed back out and puts it where it was. Throws when the server would not.
  @discardableResult public func restore(_ applied: CleanupApplied) async throws -> Set<String> {
    let back = try await server.undoTrash(applied)
    guard !back.isEmpty else { return [] }
    let present = Set(state.assets.map(\.id)), before = Set(beforeApply.map(\.id))
    // Pages that came since stay behind them.
    state.assets =
      beforeApply.filter { present.contains($0.id) || back.contains($0.id) } + state.assets.filter { !before.contains($0.id) }
    state.years = byYear(state.assets)
    return back
  }
}
