import AVFoundation
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Testing
@testable import FeatureCleanup

/// Bursts and duplicates on their screen (`cleanup_series_queue_test`, the bursts and duplicates e2e): the button's words are
/// what it does, chips never apply, a refused duplicate never trashes every copy.
@MainActor struct SeriesModelTests {
  static func burst(_ id: String, _ n: Int, suggested: Int = 0) -> CleanupSeries {
    let assets = (0..<n).map { photo("\(id)\($0)", bytes: 1000) }
    return CleanupSeries(id: id, assets: assets, suggested: [assets[suggested].id], source: .burstId)
  }

  private func bursts(_ h: Harness, _ groups: [CleanupSeries]) async -> SeriesModel {
    h.server.change { $0.groups = groups }
    let model = h.feature.series(.bursts)!
    await model.load()
    return model
  }

  @Test func tappingFramesChangesTheWordsAndAppliesNothing() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3)])
    let s = model.top!
    #expect(model.title == "Bursts & series · 1 of 1")
    #expect(model.label(s) == "Keep 1 · Trash 2" && model.frame(s) == 0)
    model.flip(s, "s1")
    #expect(model.label(s) == "Keep 2 · Trash 1")
    model.flip(s, "s0")
    model.flip(s, "s1")
    #expect(model.label(s) == "Trash all 3" && model.outcome(s).kind == .trashAll)
    #expect(model.pending == 0 && !h.server.calls.contains("commit"))
  }

  @Test func aFramesVideoPlaysOnItsCardAndAPhotoHasNone() async {
    let h = Harness()
    h.video = { _ in PlayableVideo(AVURLAsset(url: URL(filePath: "/dev/null"))) }
    let clip = CleanupAsset(id: "v", isVideo: true)
    h.server.change { $0.duplicates = [CleanupSeries(id: "d", assets: [clip, photo("p")], suggested: ["v"], source: .duplicates)] }
    let model = h.feature.series(.duplicates)!
    await model.load()
    #expect(await model.video(clip)?(clip) != nil)
    #expect(model.video(photo("p")) == nil)
    #expect(Harness().feature.series(.duplicates)!.video(clip) == nil)
  }

  @Test func chipsChangeTheSelectionAndTheStampSaysTheButtonsWords() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3)])
    let s = model.top!
    model.pick(s, .all)
    #expect(model.label(s) == "Keep all 3" && model.chip(s) == .all)
    model.pick(s, .instead)
    #expect(model.label(s) == "Stack 3" && model.chip(s) == .instead)
    #expect(model.stamp(s, .forward) == "Stack 3" && model.stamp(s, .back) == "Skip" && model.stamp(s, .up) == "Stack 3")
    // A tapped frame turns the switch off and flips from what was shown.
    model.flip(s, "s2")
    #expect(model.chip(s) == nil && model.label(s) == "Keep 2 · Trash 1")
    model.pick(s, .suggested)
    #expect(model.chip(s) == .suggested && model.pending == 0)
  }

  @Test func skipMovesOnWithNothingMarkedAndUpStacks() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3), Self.burst("t", 2), Self.burst("u", 2)])
    #expect(model.decide(model.top!, .back))
    #expect(model.top?.id == "t" && model.pending == 0)
    model.undo()
    #expect(model.top?.id == "s" && model.returning?.from == .back)
    #expect(model.decide(model.top!, .up))
    #expect(model.top?.id == "t" && model.pending == 1)
    model.undo()
    #expect(model.returning?.from == .up && !model.state.isInstead(model.top!))
    #expect(model.decide(model.top!, .forward))
    #expect(model.top?.id == "t")
  }

  /// Every copy of a duplicate marked for trash: refused, the card stays and says why; "Not duplicates" dismisses.
  @Test func duplicatesNeverTrashEveryCopy() async {
    let h = Harness()
    let pair = CleanupSeries(id: "d", assets: [photo("x"), photo("y")], suggested: ["x"], source: .duplicates)
    h.server.change { $0.duplicates = [pair] }
    let model = h.feature.series(.duplicates)!
    await model.load()
    let s = model.top!
    model.flip(s, "x")
    #expect(model.label(s) == "Keep at least one copy" && !model.canApply(s))
    #expect(!model.decide(s, .forward) && model.refusal == "Keep at least one copy" && model.top?.id == "d")
    #expect(!model.decide(s, .up) && model.stamp(s, .up) == nil)
    model.pick(s, .instead)
    #expect(model.label(s) == "Not duplicates" && model.decide(s, .forward) && model.refusal == nil)
    #expect(model.phase == .finish)
    let end = await model.apply()
    #expect(end == .allClear || end == .closes)
    #expect(h.server.calls.contains("dismiss d") && !h.server.calls.contains("resolve"))
  }

  @Test func applyingSendsOneCommitAndOneStackAndTheTrashCanComeBack() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3, suggested: 1), Self.burst("t", 2)])
    model.decide(model.top!, .forward)
    model.decide(model.top!, .up)
    #expect(model.summary.series == 2 && model.summary.trash == 2 && model.summary.keep == 3)
    let end = await model.apply()
    #expect(end == .allClear)
    #expect(h.server.sentCommits.count == 1 && h.server.sentCommits[0].trash == ["s0", "s2"])
    #expect(h.server.calls.contains("stack t0,t1"))
    #expect(h.lastSaid == "Trashed 2 assets" && h.said.last?.1 == true)
    h.undos.last?()
    await settle()
    #expect(h.server.calls.contains("restore s0,s2"))
  }

  @Test func duplicatesSayTheGroupsDoNotComeBack() async {
    let h = Harness()
    let pair = CleanupSeries(id: "d", assets: [photo("x"), photo("y")], suggested: ["x"], source: .duplicates)
    h.server.change { $0.duplicates = [pair] }
    let model = h.feature.series(.duplicates)!
    await model.load()
    model.decide(model.top!, .forward)
    _ = await model.apply()
    #expect(h.lastSaid == "1 copy moved to the trash. Undo restores the copies, not the groups.")
  }

  @Test func offlineApplySendsNothing() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 2)])
    model.decide(model.top!, .forward)
    h.online.value = false
    #expect(await model.apply() == .stays)
    #expect(!h.server.calls.contains("commit") && model.pending == 1)
  }

  @Test func theSeriesLessonIsItsOwnAndShowsOnce() async {
    let h = Harness()
    let first = await bursts(h, [Self.burst("s", 2)])
    #expect(first.showsLesson && h.feature.prefs.seriesOverlaySeen && !h.feature.prefs.overlaySeen)
    let again = h.feature.series(.bursts)!
    await again.load()
    #expect(!again.showsLesson)
  }

  @Test func theGridKeepsTheSuggestionForAll() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3), Self.burst("t", 2)])
    model.setView(.grid)
    model.flip(model.state.series[0], "s1")
    model.keepSuggestedForAll()
    #expect(model.pending == 2 && model.label(model.state.series[0]) == "Keep 1 · Trash 2")
  }

  @Test func theDetailsSheetsKeepOrTrashOneFrame() async {
    let h = Harness()
    let model = await bursts(h, [Self.burst("s", 3)])
    let s = model.top!
    model.flipTo(s, "s2", keep: true)
    #expect(model.label(s) == "Keep 2 · Trash 1")
    model.flipTo(s, "s2", keep: true)
    #expect(model.label(s) == "Keep 2 · Trash 1")
    model.flipTo(s, "s0", keep: false)
    #expect(model.label(s) == "Keep 1 · Trash 2" && model.pending == 0)
  }
}
