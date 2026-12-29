import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Observation

/// Bursts and duplicates, a whole series to a card, over `CleanupSeriesSession`. The selection changes only by tapping
/// frames or a chip; one button applies it, and its words say exactly what it does.
@MainActor @Observable
public final class SeriesModel {
  public private(set) var state: CleanupSeriesState
  public var phase = SessionModel.Phase.cards
  /// The frame shown big, per series; the suggested one first.
  public private(set) var frames: [String: Int] = [:]
  public private(set) var returning: (id: String, from: DeckThrow)?
  public private(set) var question: TrashQuestion?
  public var showsLesson = false
  public var asksToClose = false
  /// A refused swipe right: the card resists and says why.
  public private(set) var refusal: String?
  @ObservationIgnored let feature: CleanupFeature
  @ObservationIgnored let session: CleanupSeriesSession
  @ObservationIgnored public let pictures: CleanupPictures
  @ObservationIgnored public var onClose: () -> Void = {}

  init(_ feature: CleanupFeature, _ queue: CleanupQueue, user: String) {
    self.feature = feature
    let ports = feature.ports
    session = CleanupSeriesSession(queue, user: user, server: ports.server, store: ports.store, trashEnabled: ports.trashEnabled)
    state = session.state
    pictures = CleanupPictures(ports.picture)
    session.onChange = { [weak self] in self?.changed($0) }
  }

  private func changed(_ new: CleanupSeriesState) {
    state = new
    // Only the top and the next series are built, so later previews wait.
    pictures.prepare(Array(new.undecided.prefix(2)).flatMap(\.assets))
  }

  public var queue: CleanupQueue { state.queue }
  public var isDuplicates: Bool { queue == .duplicates }
  var words: CleanupWords { feature.words }
  /// How a frame's video is played on its card; nil for a photo, or where the app plays none.
  func video(_ asset: CleanupAsset) -> (@Sendable (CleanupAsset) async -> PlayableVideo?)? { asset.isVideo ? feature.ports.video : nil }
  public var view: CleanupPrefs.View { feature.prefs.view(queue) }
  public var isOnline: Bool { feature.reachable }
  public var trashEnabled: Bool { feature.ports.trashEnabled() }

  public func load() async {
    await session.load()
    guard state.load.isReady else { return }
    if state.restoredMarks { feature.hooks.say(feature.strings(S.cleanup_restored_marks), nil) }
    if state.series.isEmpty, !state.hasMore { phase = .done(.allClear) }
    if !feature.prefs.seriesOverlaySeen, view == .swipe {
      showsLesson = true
      feature.change { $0.seriesOverlaySeen = true }
    }
  }

  public func loadMore() async { await session.loadMore() }
  public func replayLesson() { showsLesson = true }
  public func setView(_ view: CleanupPrefs.View) { feature.change { $0.set(view, queue) } }

  // MARK: Top bar

  /// "Bursts & series · 3 of 24": duplicates arrive whole, so their total is every group.
  public var title: String {
    words.title(words.queue(queue), index: min(state.decided + 1, max(state.series.count, 1)), total: state.series.count)
  }

  public var pending: Int { state.pendingCount }
  public var top: CleanupSeries? { state.undecided.first }
  public var behind: CleanupSeries? { state.undecided.dropFirst().first }

  // MARK: A series

  public func frame(_ series: CleanupSeries) -> Int {
    frames[series.id] ?? series.assets.firstIndex { series.suggested.contains($0.id) } ?? 0
  }

  public func show(_ series: CleanupSeries, frame: Int) {
    frames[series.id] = min(max(frame, 0), max(series.assets.count - 1, 0))
  }

  /// The big frame or a thumbnail: keep or trash it.
  public func flip(_ series: CleanupSeries, _ photo: String) {
    refusal = nil
    session.flip(series.id, photo)
  }

  /// The details sheet's Keep or Trash on one frame.
  public func flipTo(_ series: CleanupSeries, _ photo: String, keep: Bool) {
    refusal = nil
    if state.isKept(series, photo) != keep || state.isInstead(series) { session.set(photo, keep: keep) }
  }

  public func pick(_ series: CleanupSeries, _ pick: CleanupPick) {
    refusal = nil
    session.pick(series.id, pick)
  }

  /// Which chip matches what is selected.
  public func chip(_ series: CleanupSeries) -> CleanupPick? {
    if state.isInstead(series) { return .instead }
    let kept = Set(series.assets.map(\.id).filter { state.isKept(series, $0) })
    if kept == series.suggested { return .suggested }
    return kept.count == series.assets.count ? .all : nil
  }

  public func outcome(_ series: CleanupSeries) -> CleanupOutcome { state.outcome(series) }
  public func label(_ series: CleanupSeries) -> String { words.outcome(state.outcome(series)) }
  public func canApply(_ series: CleanupSeries) -> Bool { state.decision(for: series) != nil }

  /// "KEEP 2 · TRASH 4", "SKIP", "STACK 6": the stamp of a drag (uppercased by the card).
  public func stamp(_ series: CleanupSeries, _ direction: DeckThrow) -> String? {
    switch direction {
    case .forward: label(series)
    case .back: feature.strings(S.skip)
    case .up:
      isDuplicates ? nil : feature.strings(S.cleanup_series_apply_stack, ["count": .text(words.number(series.assets.count))])
    }
  }

  /// A throw or a button. False when refused, and the card stays.
  @discardableResult public func decide(_ series: CleanupSeries, _ direction: DeckThrow) -> Bool {
    returning = nil
    switch direction {
    case .forward:
      guard session.decide(series.id) else {
        refusal = feature.strings(S.cleanup_series_keep_one_copy)
        return false
      }
    case .back: session.skip(series.id)
    case .up: guard session.stack(series.id) else { return false }
    }
    refusal = nil
    if view == .swipe, state.undecided.isEmpty, !state.hasMore { phase = .finish }
    return true
  }

  public func undo() {
    let open = Set(state.undecided.map(\.id))
    let was = Dictionary(state.series.map { ($0.id, state.marks.decision($0.id)) }) { a, _ in a }
    session.undo()
    if let back = state.undecided.first(where: { !open.contains($0.id) }) {
      let from: DeckThrow = switch was[back.id] ?? nil {
      case .skip: .back
      case .stack: .up
      default: .forward
      }
      returning = (back.id, from)
    }
    if phase == .finish { phase = .cards }
  }

  public var canUndo: Bool { state.marks.canUndo }

  /// The grid's "Keep the suggestion for all".
  public func keepSuggestedForAll() { session.keepSuggestedForAll() }

  /// The grid's own button on a series: applies it, or as it now stands.
  public func decideInGrid(_ series: CleanupSeries) {
    if state.isPending(series) { return }
    decide(series, .forward)
  }

  public func isPending(_ series: CleanupSeries) -> Bool { state.isPending(series) }

  // MARK: Finishing

  public struct Summary: Hashable, Sendable {
    public let series: Int
    public let keep: Int
    public let trash: Int
    public let trashBytes: Int64
    public let left: Int
  }

  public var summary: Summary {
    let pending = state.series.filter(state.isPending)
    var keep = 0, trash = 0, bytes: Int64 = 0
    for series in pending {
      for asset in series.assets {
        if state.willKeep(series, asset.id) {
          keep += 1
        } else {
          trash += 1
          bytes += asset.bytes
        }
      }
    }
    return Summary(series: pending.count, keep: keep, trash: trash, trashBytes: bytes, left: state.undecided.count)
  }

  public var applying: CleanupProgress? { state.applying }

  @discardableResult public func apply() async -> ApplyEnd {
    guard isOnline else {
      feature.hooks.say(feature.strings(S.action_offline), nil)
      return .stays
    }
    let applied = await session.apply(ask)
    switch applied.status {
    case .cancelled: return .stays
    case .lookupFailed, .failed:
      feature.hooks.say(words.failure(applied), nil)
      return .stays
    case .applied: break
    }
    if !applied.ids.isEmpty { feature.hooks.changed() }
    if !applied.trashed.isEmpty { feature.hooks.trashedOnServer(applied.trashed) }
    let said = words.applied(applied, trashEnabled: trashEnabled, duplicates: isDuplicates)
    let undo = undoing(applied)
    if !said.isEmpty { feature.hooks.say(said, undo) }
    if state.series.isEmpty, !state.hasMore {
      phase = .done(.allClear)
      return .allClear
    }
    phase = .done(.closes)
    onClose()
    return .closes
  }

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

  public func requestClose() {
    if pending > 0, state.applying == nil { asksToClose = true } else { onClose() }
  }

  public func discardAndClose() {
    session.discard()
    asksToClose = false
    onClose()
  }

  public func leave() {
    answer(false)
    pictures.clear()
  }

  public func settled() async { await session.settled() }
}
