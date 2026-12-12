import CoreModel
import Foundation
import GalleryStrings
import Observation

/// The question before a trash that needs one, waiting for its answer (39.7).
public struct TrashQuestion: Identifiable {
  public let id = UUID()
  public let title: String?
  public let message: String
  public let button: String
  public let isPermanent: Bool
  let answer: CheckedContinuation<Bool, Never>
}

/// What applying ended in, for the screen (39.3).
public enum ApplyEnd: Hashable, Sendable {
  /// Declined, or nothing to ask: still on the finish screen, every mark kept.
  case stays
  /// The page goes back to where it came from.
  case closes
  /// The queue has nothing left.
  case allClear
  case dayDone(DayDone)
}

/// The end of a rewind (`cleanup_finish.dart`): what was done, the streak, and the next day.
public struct DayDone: Hashable, Sendable {
  public let monthDay: Int
  public let kept: Int
  public let favorited: Int
  public let trashed: Int
  public let freed: Int64
  public let streak: Int?
  /// The next unreviewed day with photos, around the end of the year; nil when there is none.
  public let next: Int?
  public let nextCount: Int?
}

/// The rewind of a date or a queue of photos: deck, grid, finish and review, over `CleanupSession` (39.2, 39.3, 39.4, 39.7).
@MainActor @Observable
public final class SessionModel {
  public enum Phase: Hashable, Sendable {
    case cards
    case finish
    /// "Review the N first": the photos marked for trash.
    case review
    case done(ApplyEnd)
  }

  public private(set) var state: CleanupState
  public var phase = Phase.cards
  /// In button mode, the photo shown.
  public private(set) var position = 0
  /// Grid of a queue: chosen, not yet marked.
  public private(set) var selection: [String] = []
  /// The card that came back with the last undo, and where it had gone.
  public private(set) var returning: (id: String, from: DeckThrow)?
  public private(set) var question: TrashQuestion?
  /// The first ever session: the gestures are shown once.
  public var showsLesson = false
  public var showsHoldHint = false
  public var asksToClose = false
  @ObservationIgnored let feature: CleanupFeature
  @ObservationIgnored let session: CleanupSession
  @ObservationIgnored public let pictures: CleanupPictures
  @ObservationIgnored public let today: CalendarDay
  /// What this page says when it closes, for where it came from.
  @ObservationIgnored public var onClose: () -> Void = {}

  init(_ feature: CleanupFeature, _ target: CleanupTarget, user: String) {
    self.feature = feature
    let ports = feature.ports
    session = CleanupSession(
      target, user: user, server: ports.server, store: ports.store,
      filters: target.queue.hasFilters ? feature.prefs.filters(target.queue) : nil, trashEnabled: ports.trashEnabled)
    state = session.state
    pictures = CleanupPictures(ports.picture)
    today = ports.today()
    session.onChange = { [weak self] in self?.changed($0) }
    session.onDayCompleted = { [weak feature] in if let day = target.date { feature?.dayFinished(day) } }
  }

  private func changed(_ new: CleanupState) {
    state = new
    pictures.prepare(new.undecided)
  }

  public var target: CleanupTarget { state.target }
  public var isRewind: Bool { target.date != nil }
  var words: CleanupWords { feature.words }
  public var view: CleanupPrefs.View { feature.prefs.view(target.queue) }
  public var deckMode: CleanupPrefs.DeckMode { feature.prefs.deckMode }
  public var isOnline: Bool { feature.reachable }
  public var trashEnabled: Bool { feature.ports.trashEnabled() }

  // MARK: Loading

  public func load() async {
    await session.load()
    guard state.load.isReady else { return }
    if state.restoredMarks { feature.hooks.say(feature.strings(S.cleanup_restored_marks), nil) }
    if state.assets.isEmpty, !state.hasMore, !isRewind { phase = .done(.allClear) }
    lessons()
  }

  /// Shown once each and seen as soon as they show.
  private func lessons() {
    if view == .swipe, !feature.prefs.overlaySeen {
      showsLesson = true
      feature.change { $0.overlaySeen = true }
    } else if view == .grid, !feature.prefs.gridHintSeen {
      showsHoldHint = true
      feature.change { $0.gridHintSeen = true }
    }
  }

  public func replayLesson() { showsLesson = true }

  public func loadMore() async { await session.loadMore() }

  public func setFilters(_ filters: CleanupFilters) async {
    feature.change { $0.set(filters) }
    await session.setFilters(filters)
  }

  public var filters: CleanupFilters? { state.filters }

  // MARK: Top bar

  /// "29 Oct · 16 of 42", "Blurry & botched · 12 of 87".
  public var title: String {
    let what = target.date.map { words.monthDay($0) } ?? words.queue(target.queue)
    return words.title(what, index: min(state.decided + 1, max(state.total, 1)), total: state.total)
  }

  /// Done's badge.
  public var pending: Int { state.marks.count }
  public var canFinish: Bool { state.load.isReady }

  /// The current year of a rewind, for its line ("2019 · 7 years ago").
  public var currentYear: Int? {
    guard let top = top else { return state.years.last?.year }
    return state.years.first { $0.assets.contains { $0.id == top.id } }?.year
  }

  // MARK: The deck

  /// The card on top: the first undecided one.
  public var top: CleanupAsset? { state.undecided.first }
  public var behind: CleanupAsset? { state.undecided.dropFirst().first }

  public func setView(_ view: CleanupPrefs.View) {
    feature.change { $0.set(view, target.queue) }
    selection = []
    if view == .grid, !feature.prefs.gridHintSeen {
      showsHoldHint = true
      feature.change { $0.gridHintSeen = true }
    }
  }

  public func setDeckMode(_ mode: CleanupPrefs.DeckMode) {
    feature.change { $0.deckMode = mode }
    position = state.assets.firstIndex { state.marks[$0.id] == nil } ?? 0
  }

  /// A throw, a button or the details sheet. The last card of a deck opens the finish screen.
  public func mark(_ id: String, _ mark: CleanupMark) {
    returning = nil
    session.mark(id, mark)
    if view == .swipe, state.undecided.isEmpty, !state.hasMore { phase = .finish }
  }

  /// Button mode: marks the photo shown and goes to the next undecided one after it, round to the start.
  public func markShown(_ mark: CleanupMark) {
    guard let shown else { return }
    session.mark(shown.id, mark)
    let assets = state.assets
    if let next = (1...max(assets.count, 1)).lazy.map({ (self.position + $0) % assets.count }).first(where: {
      self.state.marks[assets[$0].id] == nil
    }) {
      position = next
    } else if !state.hasMore {
      phase = .finish
    }
  }

  public var shown: CleanupAsset? { state.assets.indices.contains(position) ? state.assets[position] : top }

  /// Sideways in button mode: without marking.
  public func move(_ by: Int) {
    guard !state.assets.isEmpty else { return }
    position = min(max(position + by, 0), state.assets.count - 1)
    if position >= state.assets.count - CleanupLimits.prefetchRemaining { Task { await loadMore() } }
  }

  /// One step back. The card that comes back comes from where it went.
  public func undo() {
    let before = state.marks
    session.undo()
    guard let id = before.ids.first(where: { before[$0] != state.marks[$0] }) else { return }
    returning = before[id].map { (id, DeckRules.direction($0)) }
    if let at = state.assets.firstIndex(where: { $0.id == id }) { position = at }
    if phase == .finish { phase = .cards }
  }

  public var canUndo: Bool { state.marks.canUndo }

  // MARK: Grids

  /// The rewind's grid: none, keep, favorite, trash, none. Never opens the finish screen: the user may still be cycling.
  public func cycle(_ id: String) { session.cycle(id) }

  public func keepTheRest(year: Int) { session.keepTheRest(year: year) }

  public func untouched(year: Int) -> Int { session.untouched(year: year).count }

  public func toggle(_ id: String) {
    if let at = selection.firstIndex(of: id) { selection.remove(at: at) } else { selection.append(id) }
  }

  /// A drag across tiles chooses them all.
  public func select(_ ids: [String]) { for id in ids where !selection.contains(id) { selection.append(id) } }

  public func selectAll() { select(state.assets.map(\.id)) }
  public func clearSelection() { selection = [] }

  public var selectedBytes: Int64 {
    let chosen = Set(selection)
    return state.assets.filter { chosen.contains($0.id) }.reduce(0) { $0 + $1.bytes }
  }

  /// In the order they were chosen, which is the order requests list them in.
  public func markSelection(_ mark: CleanupMark) {
    session.mark(selection, mark)
    selection = []
  }

  // MARK: Finishing

  public struct Summary: Hashable, Sendable {
    public let kept: Int
    public let favorited: Int
    public let trash: Int
    public let trashBytes: Int64
    public let left: Int
    public let decided: Int
    public let total: Int
    /// Nothing left: a rewind finishes, a queue applies.
    public let allDecided: Bool
  }

  public var summary: Summary {
    let marks = state.marks, byId = Dictionary(state.assets.map { ($0.id, $0) }) { a, _ in a }
    let trash = marks.ids(.trash)
    return Summary(
      kept: marks.count(.keep), favorited: marks.count(.favorite), trash: trash.count,
      trashBytes: trash.compactMap { byId[$0]?.bytes }.reduce(0, +), left: state.undecided.count, decided: state.decided,
      total: state.total, allDecided: state.undecided.isEmpty && !state.hasMore)
  }

  public var trashMarked: [CleanupAsset] { state.assets.filter { state.marks[$0.id] == .trash } }

  /// "Review the N first": a tap keeps it instead.
  public func rescue(_ id: String) {
    session.mark(id, .keep)
    if trashMarked.isEmpty { phase = .finish }
  }

  public var applying: CleanupProgress? { state.applying }

  public enum Apply: Hashable, Sendable {
    /// Queues, and a rewind that stops for now.
    case apply
    /// A rewind with every photo decided.
    case finishDay
    case keepTheRestAndFinish
  }

  /// Nothing is said to have happened before the server has answered; a refusal leaves every mark as it was.
  @discardableResult public func apply(_ kind: Apply) async -> ApplyEnd {
    guard isOnline else {
      feature.hooks.say(feature.strings(S.action_offline), nil)
      return .stays
    }
    let before = summary, decidedBefore = state.decided
    let applied: CleanupApplied = switch kind {
    case .apply: await session.applyAndStop(ask)
    case .finishDay: await session.finishDay(ask)
    case .keepTheRestAndFinish: await session.finishDay(keepTheRest: true, ask)
    }
    switch applied.status {
    case .cancelled: return .stays
    case .lookupFailed, .failed:
      feature.hooks.say(words.failure(applied), nil)
      return .stays
    case .applied: break
    }
    if !applied.ids.isEmpty { feature.hooks.changed() }
    if !applied.trashed.isEmpty { feature.hooks.trashedOnServer(applied.trashed) }
    let undo = undoing(applied)
    if isRewind, applied.dayCompleted {
      let end = ApplyEnd.dayDone(await dayDone(applied, freed: before.trashBytes))
      phase = .done(end)
      if !applied.trashed.isEmpty { feature.hooks.say(words.applied(applied, trashEnabled: trashEnabled), undo) }
      return end
    }
    if isRewind {
      let key = applied.trashed.isEmpty ? S.cleanup_saved_toast : trashEnabled ? S.cleanup_saved_toast_trashed : S.cleanup_saved_toast_deleted
      let position = words.number(min(decidedBefore + 1, max(state.total, 1)))
      feature.hooks.say(feature.strings(key, ["count": .text(words.number(applied.trashed.count)), "position": .text(position)]), undo)
      phase = .done(.closes)
      onClose()
      return .closes
    }
    let said = words.applied(applied, trashEnabled: trashEnabled)
    if !said.isEmpty { feature.hooks.say(said, undo) }
    if state.assets.isEmpty, !state.hasMore {
      phase = .done(.allClear)
      return .allClear
    }
    phase = .done(.closes)
    onClose()
    return .closes
  }

  /// The trash's undo: exactly what the server trashed comes back. None with the trash off.
  private func undoing(_ applied: CleanupApplied) -> (@MainActor () -> Void)? {
    guard applied.canUndoTrash else { return nil }
    return { [session, feature] in
      _ = Task {
        do {
          try await session.restore(applied)
          feature.hooks.changed()
        } catch {
          feature.hooks.say(feature.strings(S.cleanup_apply_failed), nil)
        }
      }
    }
  }

  private func dayDone(_ applied: CleanupApplied, freed: Int64) async -> DayDone {
    let day = target.date ?? 0
    let calendar = try? await feature.ports.server.calendar()
    let next = calendar?.nextUnreviewed(after: day)
    return DayDone(
      monthDay: day, kept: applied.kept, favorited: applied.favorited, trashed: applied.trashed.count,
      freed: applied.trashed.isEmpty ? 0 : freed, streak: calendar?.streak,
      next: next, nextCount: next.flatMap { calendar?.day($0)?.assetCount })
  }

  /// Asks the screen, and waits for its answer.
  private func ask(_ check: CleanupTrashCheck) async -> Bool {
    guard let words = words.confirmation(check) else { return true }
    return await withCheckedContinuation { answer in
      question = TrashQuestion(
        title: words.title, message: words.message, button: words.button, isPermanent: !check.trashEnabled, answer: answer)
    }
  }

  public func answer(_ yes: Bool) {
    guard let question else { return }
    self.question = nil
    question.answer.resume(returning: yes)
  }

  // MARK: Closing

  /// ‹ or the edge swipe: with pending marks it asks Apply / Discard / Keep going.
  public func requestClose() {
    if pending > 0, state.applying == nil, phase != .done(.closes) {
      asksToClose = true
    } else {
      onClose()
    }
  }

  public func discardAndClose() {
    session.discard()
    asksToClose = false
    onClose()
  }

  /// The screen went away while a question was open: the answer is no.
  public func leave() {
    answer(false)
    pictures.clear()
  }

  public func settled() async { await session.settled() }
}
