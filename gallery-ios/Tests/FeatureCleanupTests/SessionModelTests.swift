import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureCleanup

/// The rewind and the photo queues on their screen (`rewind_page_test`, `cleanup_queue_page_test`, `rewind_grid_test`,
/// `cleanup_session_consistency_test`, `cleanup_trash_confirm_test`): nothing reaches the server before Apply, nothing is
/// said to have happened before the server answers, a refusal keeps every mark, and offline nothing is sent.
@MainActor struct SessionModelTests {
  private func rewind(_ h: Harness) async -> SessionModel {
    h.day()
    let model = h.feature.session(.rewind(monthDay: 815))!
    await model.load()
    return model
  }

  /// Waits for the trash question, a bounded time: a rule that stops asking fails here instead of waiting for ever.
  private func asked(_ model: SessionModel) async {
    for _ in 0..<2000 where model.question == nil { await Task.yield() }
    #expect(model.question != nil, "no question was asked")
    if model.question == nil { model.answer(false) }
  }

  @Test func theTitleCountsAndDoneCountsMarksWithNothingSent() async {
    let h = Harness()
    let model = await rewind(h)
    #expect(model.title == "Aug 15 · 1 of 5")
    #expect(model.currentYear == 2022)
    model.mark("a", .keep)
    model.mark("b", .trash)
    model.mark("c", .favorite)
    #expect(model.pending == 3 && model.title == "Aug 15 · 4 of 5" && model.currentYear == 2020)
    #expect(!h.server.calls.contains("commit") && !h.server.calls.contains("lookup"))
  }

  @Test func undoBringsBackTheLastCardFromWhereItLeft() async {
    let h = Harness()
    let model = await rewind(h)
    model.mark("a", .trash)
    model.undo()
    #expect(model.top?.id == "a" && model.pending == 0)
    #expect(model.returning?.id == "a" && model.returning?.from == .back)
  }

  @Test func theLastCardOpensTheFinishScreenButTheGridNever() async {
    let h = Harness()
    let model = await rewind(h)
    for id in ["a", "b", "c", "d"] { model.mark(id, .keep) }
    #expect(model.phase == .cards)
    model.mark("e", .trash)
    #expect(model.phase == .finish && model.summary.allDecided && model.summary.trash == 1)
    model.undo()
    #expect(model.phase == .cards)
    model.setView(.grid)
    for id in ["a", "b", "c", "d", "e"] { model.cycle(id) }
    #expect(model.phase == .cards && model.pending == 5)
  }

  /// "Apply and stop for now" commits keeps, favorites and trash without the day, says where to pick up, and goes back.
  @Test func applyAndStopSendsTheMarksWithoutCompletingTheDay() async {
    let h = Harness()
    let model = await rewind(h)
    var closed = false
    model.onClose = { closed = true }
    model.mark("a", .keep)
    model.mark("b", .trash)
    #expect(model.summary.decided == 2 && !model.summary.allDecided)
    let end = await model.apply(.apply)
    #expect(end == .closes && closed)
    let commit = h.server.sentCommits.last
    #expect(commit?.completeMonthDay == nil && commit?.keep == ["a"] && commit?.trash == ["b"])
    #expect(h.lastSaid == "Saved · 1 moved to trash · pick up at photo 3 any time")
    #expect(h.said.last?.1 == true)
    // The toast's undo restores exactly what was trashed.
    h.undos.last?()
    await settle()
    #expect(h.server.calls.contains("restore b"))
  }

  @Test func keepTheRestAndFinishCompletesTheDayAndNamesTheNext() async {
    let h = Harness()
    let model = await rewind(h)
    model.mark("a", .trash)
    let end = await model.apply(.keepTheRestAndFinish)
    guard case let .dayDone(done) = end else {
      Issue.record("no day done: \(end)")
      return
    }
    let commit = h.server.sentCommits.last
    #expect(commit?.completeMonthDay == 815 && commit?.keep == ["b", "c", "d", "e"] && commit?.trash == ["a"])
    #expect(done.next == 1011 && done.nextCount == 2 && done.trashed == 1 && done.kept == 4 && done.streak == 1)
    #expect(h.feature.finishedDays == [815])
    #expect(model.phase == .done(end))
  }

  /// A refused commit claims nothing: every mark stays, the screen stays, and it says so.
  @Test func aRefusalKeepsEveryMark() async {
    let h = Harness()
    let model = await rewind(h)
    model.mark("a", .keep)
    model.mark("b", .trash)
    h.server.change { $0.refuseCommit = .unreachable }
    var closed = false
    model.onClose = { closed = true }
    let end = await model.apply(.apply)
    #expect(end == .stays && !closed && model.pending == 2 && model.state.marks["b"] == .trash)
    #expect(h.lastSaid == english(S.cleanup_apply_failed) && h.changed == 0)
  }

  @Test func offlineNothingIsSentAndItSaysSo() async {
    let h = Harness()
    let model = await rewind(h)
    model.mark("a", .trash)
    h.online.value = false
    let end = await model.apply(.apply)
    #expect(end == .stays && model.pending == 1)
    #expect(!h.server.calls.contains("lookup") && !h.server.calls.contains("commit"))
    #expect(h.lastSaid == english(S.action_offline))
  }

  /// A photo in a shared space is confirmed once; declining sends nothing and keeps the finish screen.
  @Test func spacesAreConfirmedAndDecliningSendsNothing() async {
    let h = Harness()
    let model = await rewind(h)
    h.server.change { $0.inSpaces = ["b"] }
    model.mark("b", .trash)
    model.phase = .finish
    let applying = Task { await model.apply(.apply) }
    await asked(model)
    #expect(model.question?.title == nil && model.question?.button == "Trash")
    #expect(model.question?.message == "1 photo is also in a shared space. Trashing removes it for space members too.")
    model.answer(false)
    #expect(await applying.value == .stays)
    #expect(!h.server.calls.contains("commit") && model.pending == 1 && model.phase == .finish)
    let again = Task { await model.apply(.apply) }
    await asked(model)
    model.answer(true)
    #expect(await again.value == .closes && h.server.sentCommits.count == 1)
  }

  @Test func withTheTrashOffItIsAPermanentDeleteWithoutUndo() async {
    let h = Harness()
    h.trash.value = false
    h.server.change { $0.queue = [photo("q1"), photo("q2")] }
    let model = h.feature.session(.queue(.screenshots))!
    await model.load()
    model.mark("q1", .trash)
    let applying = Task { await model.apply(.apply) }
    await asked(model)
    #expect(model.question?.title == "Permanently delete" && model.question?.isPermanent == true)
    #expect(model.question?.message == "The trash is turned off on this server, so this photo is deleted permanently. This cannot be undone.")
    model.answer(true)
    _ = await applying.value
    #expect(h.lastSaid == "Permanently deleted 1 asset" && h.said.last?.1 == false)
  }

  @Test func anEmptiedQueueIsAllClearAndItsTrashCanBeUndone() async {
    let h = Harness()
    h.server.change { $0.queue = [photo("q1")] }
    let model = h.feature.session(.queue(.blurry))!
    await model.load()
    model.mark("q1", .trash)
    #expect(model.phase == .finish)
    h.server.change { $0.queue = [] }
    let end = await model.apply(.apply)
    #expect(end == .allClear && model.phase == .done(.allClear))
    #expect(h.lastSaid == "Trashed 1 asset" && h.changed == 1)
    h.undos.last?()
    await settle()
    #expect(h.server.calls.contains("restore q1") && h.changed == 2)
  }

  @Test func anEmptyQueueOpensOnAllClear() async {
    let h = Harness()
    let model = h.feature.session(.queue(.screenshots))!
    await model.load()
    #expect(model.phase == .done(.allClear))
  }

  @Test func backWithMarksAsksAndDiscardForgetsThem() async {
    let h = Harness()
    let model = await rewind(h)
    var closed = 0
    model.onClose = { closed += 1 }
    model.requestClose()
    #expect(closed == 1 && !model.asksToClose)
    model.mark("a", .keep)
    model.requestClose()
    #expect(closed == 1 && model.asksToClose)
    model.discardAndClose()
    await model.settled()
    #expect(closed == 2 && model.pending == 0)
    #expect(await h.store.files[CleanupStoreKey.rewind(user: "u1", monthDay: 815)] == nil)
    #expect(!h.server.calls.contains("commit"))
  }

  @Test func killedWithMarksTheNextVisitRestoresThemAndSaysSo() async {
    let h = Harness()
    let first = await rewind(h)
    first.mark("a", .keep)
    first.mark("b", .trash)
    await first.settled()
    let second = h.feature.session(.rewind(monthDay: 815))!
    await second.load()
    #expect(second.pending == 2 && second.top?.id == "c" && second.title == "Aug 15 · 3 of 5")
    #expect(h.said.contains { $0.0 == english(S.cleanup_restored_marks) })
  }

  @Test func buttonModeMovesWithoutMarkingAndMarksJumpToTheNextUndecided() async {
    let h = Harness()
    let model = await rewind(h)
    model.setDeckMode(.button)
    #expect(h.feature.prefs.deckMode == .button && h.prefs.value?.contains("button") == true)
    model.move(1)
    #expect(model.shown?.id == "b" && model.pending == 0)
    model.markShown(.trash)
    #expect(model.shown?.id == "c" && model.state.marks["b"] == .trash)
    model.move(-2)
    model.markShown(.keep)
    #expect(model.shown?.id == "c")
    model.undo()
    #expect(model.shown?.id == "a" && model.state.marks["a"] == nil)
  }

  /// The first session shows the gestures and they count as seen at once; a later one does not; How it works replays them.
  @Test func theLessonShowsOnce() async {
    let h = Harness()
    let first = await rewind(h)
    #expect(first.showsLesson && h.feature.prefs.overlaySeen)
    let second = h.feature.session(.rewind(monthDay: 815))!
    await second.load()
    #expect(!second.showsLesson)
    second.replayLesson()
    #expect(second.showsLesson)
  }

  @Test func theGridMarksTheSelectionInTheOrderChosenAndRemembersItsView() async {
    let h = Harness()
    h.server.change { $0.queue = (1...6).map { photo("q\($0)", bytes: 100) } }
    let model = h.feature.session(.queue(.screenshots))!
    await model.load()
    model.setView(.grid)
    #expect(model.showsHoldHint && h.feature.prefs.gridHintSeen && h.feature.prefs.view(.screenshots) == .grid)
    model.toggle("q3")
    model.toggle("q1")
    model.select(["q4", "q1"])
    #expect(model.selection == ["q3", "q1", "q4"] && model.selectedBytes == 300)
    model.markSelection(.trash)
    #expect(model.selection.isEmpty && model.state.marks.ids(.trash) == ["q3", "q1", "q4"])
    #expect(h.feature.prefs.view(.blurry) == .swipe)
  }

  @Test func reviewFirstRescuesAPhotoAsAKeep() async {
    let h = Harness()
    let model = await rewind(h)
    model.mark("a", .trash)
    model.mark("b", .trash)
    model.phase = .review
    model.rescue("a")
    #expect(model.state.marks["a"] == .keep && model.trashMarked.map(\.id) == ["b"] && model.phase == .review)
    model.rescue("b")
    #expect(model.phase == .finish)
  }

  @Test func filtersAreRememberedPerQueueAndMarksStay() async {
    let h = Harness()
    h.server.change { $0.queue = [photo("q1"), photo("q2")] }
    let model = h.feature.session(.queue(.blurry))!
    await model.load()
    model.mark("q1", .keep)
    var filters = CleanupFilters(.blurry)
    filters.strictness = .strict
    await model.setFilters(filters)
    #expect(model.state.marks["q1"] == .keep && h.feature.prefs.filters(.blurry).strictness == .strict)
    let next = h.feature.session(.queue(.blurry))!
    #expect(next.filters?.strictness == .strict)
  }

  /// Bursts and duplicates are series, never single photos.
  @Test func seriesQueuesAreNotPhotoSessions() {
    let h = Harness()
    #expect(h.feature.session(.queue(.bursts)) == nil && h.feature.session(.queue(.duplicates)) == nil)
    #expect(h.feature.series(.blurry) == nil && h.feature.series(.duplicates) != nil)
  }
}
