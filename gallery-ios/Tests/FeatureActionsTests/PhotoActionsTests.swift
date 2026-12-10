import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import Synchronization
import Testing
import UIDesign
import UIMotion
@testable import FeatureActions

/// Whatever is asked: a library of rows, a server that answers when it is told to, and a screen.
@MainActor final class World {
  final class Server: AssetMutations {
    struct State {
      var asked: [Mutation] = []
      var answer: @Sendable (Mutation) -> MutationResult = { MutationResult(done: $0.assets) }
      var isHeld = false
    }

    let state = Mutex(State())
    var asked: [Mutation] { state.withLock { $0.asked } }

    func start(_ mutation: Mutation) -> Task<MutationResult, Never> {
      state.withLock { $0.asked.append(mutation) }
      return Task {
        while state.withLock({ $0.isHeld }) { try? await Task.sleep(for: .milliseconds(1)) }
        return state.withLock { $0.answer }(mutation)
      }
    }
  }

  final class Library: SelectionLibrary {
    let state = Mutex<(rows: [RowKey: ViewerRow], reads: [Set<RowKey>], isHeld: Bool)>(([:], [], false))
    let (changes, changed) = AsyncThrowingStream<Void, any Error>.makeStream()

    func rows(of keys: [RowKey]) async throws -> [ViewerRow] {
      state.withLock { $0.reads.append(Set(keys)) }
      while state.withLock({ $0.isHeld }) { try? await Task.sleep(for: .milliseconds(1)) }
      return state.withLock { state in keys.compactMap { state.rows[$0] } }
    }

    func rowChanges() -> AsyncThrowingStream<Void, any Error> { changes }
  }

  final class Share: ShareFiles {
    let state = Mutex<(asked: [ShareQuality], discarded: Int)>(([], 0))
    func prepare(_: [ViewerRow], _ quality: ShareQuality, progress: @escaping @Sendable (Double) -> Void) async throws -> [SharedFile] {
      state.withLock { $0.asked.append(quality) }
      return [SharedFile(url: URL(fileURLWithPath: "/x"))]
    }

    func discard(_ files: [SharedFile]) { state.withLock { $0.discarded += files.count } }
    func sweep() {}
  }

  final class Loads: Downloads {
    let all = LiveValue<[Download]>([])
    func add(_ photos: [ViewerRow]) async -> Int { photos.filter { $0.ref.device == nil }.count }
    func cancel(_: RemoteId) async {}
    func retry(_: RemoteId) async {}
    func clear() async {}
  }

  final class Screen: ActionScreen {
    var answer = true
    var asked: [(ActionQuestion, [String])] = []
    var quality: ShareQuality? = .preview
    var choices: [[ShareQuality]] = []
    var outcome: ShareOutcome?

    func ask(_ question: ActionQuestion, _ texts: [String]) async -> Bool {
      asked.append((question, texts))
      return answer
    }

    func choose(_ qualities: [ShareQuality]) async -> ShareQuality? {
      choices.append(qualities)
      return quality
    }

    func share(_ prepare: @escaping @Sendable (@escaping @Sendable (Double) -> Void) async throws -> [SharedFile]) async -> ShareOutcome {
      if let outcome { return outcome }
      return (try? await prepare { _ in }).map { .shared($0) } ?? .failed
    }

    func crop(_: ViewerRow) {}
  }

  final class Stage: ActionStage {
    var events: [String] = []
    var flight = 0.0
    func begin(_ plan: PlannedAction, _ item: SelectionItem) async {
      events.append("begin \(plan.verb)")
      if flight > 0 { try? await Task.sleep(for: .seconds(flight)) }
      events.append("landed")
    }

    func end(_: PlannedAction, gone: Set<RowKey>, back: Set<RowKey>) async {
      events.append("gone \(gone.map(\.low).sorted()) back \(back.map(\.low).sorted())")
    }

    func cover(_: Set<RowKey>) -> CGImage? { nil }
    func celebrate() { events.append("hearts") }
  }

  let server = Server(), library = Library(), share = Share(), loads = Loads(), screen = Screen(), stage = Stage()
  let toasts = Toasts()
  let actions: PhotoActions
  var felt: [Haptic] = []
  var isOffline = false, isReadOnly = false

  init() {
    var ports = ActionPorts(library: library, mutations: server, share: share, downloads: loads)
    ports.user = { id(100) }
    ports.capabilities = { Capabilities([.trash], loaded: true) }
    ports.webAddress = { "https://photos.example.org/" }
    actions = PhotoActions(ports, toasts: toasts, strings: english)
    actions.screen = screen
    actions.feel = { [weak self] in self?.felt.append($0) }
  }

  func row(_ n: UInt64, mine: Bool = true, device: Bool = false, video: Bool = false, favorite: Bool = false) -> ViewerRow {
    var row = ViewerRow(
      ref: AssetRef(row: RowKey(low: Int64(n)), remote: id(n), device: device ? DeviceKey("d") : nil)!, createdAt: 0)
    row.owner = mine ? id(100) : id(200)
    row.isVideo = video
    row.isFavorite = favorite
    return row
  }

  func plan(_ action: PhotoAction, _ rows: [ViewerRow]) throws -> PlannedAction {
    try #require(actions.plan(action, rows, in: ActionPlace(.photos)))
  }
}

func eventually(_ what: Comment = "", _ fits: @MainActor () -> Bool) async throws {
  let end = ContinuousClock.now + .seconds(20)
  while await !fits() {
    guard ContinuousClock.now < end else {
      Issue.record(what)
      return
    }
    try await Task.sleep(for: .milliseconds(1))
  }
}

@MainActor struct PhotoActionsTests {
  /// Spec 5: the flight starts at the tap, and nothing claims success before the server.
  @Test func theFlightStartsAtTheTapAndNothingIsSaidBeforeTheServerAnswers() async throws {
    let w = World()
    w.server.state.withLock { $0.isHeld = true }
    let plan = try w.plan(.archive, [w.row(1), w.row(2)])
    let task = Task { await w.actions.perform(plan, .action(.archive), on: w.stage) }
    try await eventually { w.stage.events == ["begin archive", "landed"] }
    #expect(w.server.asked == [.archive([id(1), id(2)])])
    try await Task.sleep(for: .milliseconds(30))
    #expect(w.toasts.current == nil && w.felt.isEmpty && w.stage.events.count == 2)
    w.server.state.withLock {
      $0.answer = { MutationResult(done: $0.assets, undo: .unarchive($0.assets)) }
      $0.isHeld = false
    }
    #expect(await task.value)
    #expect(w.toasts.current?.text == "2 added to Archive" && w.felt == [.confirm])
    #expect(w.stage.events.last == "gone [1, 2] back []")
  }

  @Test func aFastServerWaitsForTheFlight() async throws {
    let w = World()
    w.stage.flight = 0.2
    let plan = try w.plan(.delete, [w.row(1)])
    let task = Task { await w.actions.perform(plan, .action(.delete), on: w.stage) }
    try await eventually { !w.server.asked.isEmpty }
    #expect(w.toasts.current == nil, "the photo is still in the air")
    _ = await task.value
    #expect(w.toasts.current?.text == "1 moved to trash" && w.stage.events == ["begin trash", "landed", "gone [1] back []"])
  }

  @Test func aRefusalBringsThePhotosBackWithAMessage() async throws {
    let w = World()
    w.server.state.withLock {
      $0.answer = { _ in
        MutationResult(done: [id(1)], failed: [id(2): .forbidden], undo: .restore([id(1)]), error: .forbidden)
      }
    }
    let worked = await w.actions.perform(try w.plan(.delete, [w.row(1), w.row(2)]), .action(.delete), on: w.stage)
    #expect(!worked && w.stage.events.last == "gone [1] back [2]")
    #expect(w.toasts.current?.text == "1 moved to trash. 1 photo could not be changed" && w.toasts.current?.undo != nil)
    #expect(w.felt == [.reject])
  }

  @Test func undoIsAskedOfTheServerAndSaysNothingWhenItWorks() async throws {
    let w = World()
    w.server.state.withLock { $0.answer = { MutationResult(done: $0.assets, undo: .restore($0.assets)) } }
    _ = await w.actions.perform(try w.plan(.delete, [w.row(1)]), .action(.delete), on: w.stage)
    let toast = try #require(w.toasts.current)
    toast.undo?()
    try await eventually { w.server.asked == [.trash([id(1)]), .restore([id(1)])] }
    #expect(w.felt.last == .tick && w.toasts.current?.id == toast.id)
    w.server.state.withLock { $0.answer = { _ in MutationResult(failed: [id(1): .unreachable], error: .unreachable) } }
    toast.undo?()
    try await eventually { w.toasts.current?.text == "The server cannot be reached. Nothing was changed." }
    #expect(w.felt.last == .reject)
  }

  /// 16.4: only what can be taken back has an Undo.
  @Test func whatCannotBeTakenBackHasNoUndo() async throws {
    let w = World()
    _ = await w.actions.perform(try w.plan(.stack, [w.row(1), w.row(2)]), .action(.stack), on: w.stage)
    #expect(w.toasts.current?.text == "Stacked 2 assets" && w.toasts.current?.undo == nil)
  }

  @Test func aFavoriteIsFeltAtTheTapAndTheHeartsFlyWhenTheServerHasIt() async throws {
    let w = World()
    w.server.state.withLock { $0.isHeld = true }
    let plan = try w.plan(.favorite, [w.row(1)])
    let task = Task { await w.actions.perform(plan, .action(.favorite), on: w.stage) }
    try await eventually { w.felt == [.toggle] }
    #expect(!w.stage.events.contains("hearts"))
    w.server.state.withLock { $0.isHeld = false }
    _ = await task.value
    #expect(w.stage.events.contains("hearts") && w.toasts.current == nil, "the heart on the photo says it")
    w.server.state.withLock { $0.answer = { _ in MutationResult(failed: [id(1): .forbidden], error: .forbidden) } }
    _ = await w.actions.perform(plan, .action(.favorite), on: w.stage)
    #expect(w.toasts.current?.text == "1 photo could not be changed" && w.stage.events.filter { $0 == "hearts" }.count == 1)
    _ = await w.actions.perform(try w.plan(.favorite, [w.row(1, favorite: true)]), .action(.favorite), on: w.stage)
    #expect(w.stage.events.filter { $0 == "hearts" }.count == 1, "none for taking it away")
  }

  @Test func whoSaysNoIsAskedNothingOfTheServer() async throws {
    let w = World()
    w.actions.ports.mutations.start(.archive([])).cancel()
    let before = w.server.asked.count
    var gone = w.row(1, device: true)
    gone.isTrashed = true
    let plan = try #require(w.actions.plan(.delete, [gone], in: ActionPlace(.trash)))
    w.screen.answer = false
    #expect(await !w.actions.perform(plan, .action(.delete), on: w.stage))
    #expect(w.server.asked.count == before && w.stage.events.isEmpty && w.toasts.current == nil)
    #expect(w.screen.asked.first?.1 == [
      "These items will be permanently deleted from the server and deleted from Photos on this device, with iCloud Photos also from "
        + "iCloud and your other devices. Recently Deleted keeps the copies for up to 30 days.",
    ])
    w.screen.answer = true
    #expect(await w.actions.perform(plan, .action(.delete), on: w.stage))
    #expect(w.server.asked.last == .deleteForGood([id(1)], copies: [DeviceKey("d")]))
  }

  /// 16d: declining the system's question leaves everything as it was, and nothing is said.
  @Test func decliningTheSystemBringsThemBackSilently() async throws {
    let w = World()
    w.server.state.withLock { $0.answer = { _ in MutationResult(declined: true, copiesKept: 1) } }
    #expect(await !w.actions.perform(try w.plan(.delete, [w.row(1)]), .action(.delete), on: w.stage))
    #expect(w.stage.events.last == "gone [] back [1]" && w.toasts.current == nil && w.felt.isEmpty)
  }

  @Test func photosThatVanishedAreToldButNotThoseThatWentByThis() async throws {
    let w = World()
    w.server.state.withLock { $0.isHeld = true }
    let plan = try w.plan(.archive, [w.row(1)])
    let task = Task { await w.actions.perform(plan, .action(.archive), on: w.stage) }
    try await eventually { !w.server.asked.isEmpty }
    w.actions.vanished([RowKey(low: 1)])
    #expect(w.toasts.current == nil)
    w.actions.vanished([RowKey(low: 1), RowKey(low: 2), RowKey(low: 3)])
    #expect(w.toasts.current?.text == "2 selected photos are no longer here")
    w.server.state.withLock { $0.isHeld = false }
    _ = await task.value
    w.actions.vanished([RowKey(low: 1)])
    #expect(w.toasts.current?.text == "1 selected photo is no longer here")
  }

  @Test func withoutTheServerOnlyWhatNeedsItIsDisabledAndInViewOnlyModeNothingIsOffered() {
    let w = World()
    var ports = ActionPorts(library: w.library, mutations: w.server, share: w.share, downloads: w.loads)
    ports.isOffline = { true }
    ports.isReadOnly = { true }
    let actions = PhotoActions(ports, toasts: w.toasts, strings: english)
    #expect(actions.isDisabled(.action(.archive)) && actions.isDisabled(.addTo) && !actions.isDisabled(.action(.share)))
    #expect(!w.actions.isDisabled(.action(.archive)))
    #expect(actions.policy(ActionPlace(.photos)).policy.readOnly)
    #expect(!actions.can(.addTo) && !actions.can(.action(.upload)) && !actions.can(.action(.tag)))
    // The switch alone says who removes copies; in view-only mode no bar is shown at all.
    #expect(actions.can(.action(.removeDeviceCopy)) == DeviceDeletionSwitch.isOn)
    #expect(actions.can(.action(.share)) && actions.can(.action(.stack)))
  }

  /// A server without the locked folder offers no way into it, from the viewer or a selection (30.3).
  @Test func lockingIsOfferedOnlyWhereTheServerHasTheFolder() {
    let w = World()
    #expect(!w.actions.can(.action(.lock)))
    var ports = ActionPorts(library: w.library, mutations: w.server, share: w.share, downloads: w.loads)
    ports.user = { id(100) }
    ports.capabilities = { Capabilities([.trash, .lockedFolder], loaded: true) }
    let actions = PhotoActions(ports, toasts: w.toasts, strings: english)
    #expect(actions.can(.action(.lock)))
    let photos = actions.photos([w.row(1)], in: ActionPlace(.photos)), policy = actions.policy(ActionPlace(.photos))
    let without = SelectionOffer(photos, in: ActionPlace(.photos), policy) { w.actions.can($0) }
    let with = SelectionOffer(photos, in: ActionPlace(.photos), policy) { actions.can($0) }
    #expect(!(without.bar + without.menu).contains(.action(.lock)) && (with.bar + with.menu).contains(.action(.lock)))
  }

  // MARK: Files

  @Test func sharingAsksForTheQualityWhenItWasHeldAndCleansUp() async {
    let w = World()
    await w.actions.share([w.row(1)], asks: false)
    #expect(w.share.state.withLock { $0.asked } == [.original] && w.share.state.withLock { $0.discarded } == 1)
    await w.actions.share([w.row(1), w.row(2, video: true)], asks: true)
    #expect(w.share.state.withLock { $0.asked } == [.original, .preview] && w.screen.choices == [[.original, .preview]])
    await w.actions.share([w.row(2, video: true)], asks: true)
    #expect(w.screen.choices.last == [.original], "there are no small copies of videos")
    w.screen.quality = nil
    await w.actions.share([w.row(1)], asks: true)
    #expect(w.share.state.withLock { $0.asked }.count == 3)
    w.screen.outcome = .cancelled
    await w.actions.share([w.row(1)], asks: false)
    #expect(w.toasts.current == nil)
    w.screen.outcome = .failed
    await w.actions.share([w.row(1)], asks: false)
    #expect(w.toasts.current?.text == "The photos could not be prepared for sharing" && w.felt == [.reject])
  }

  @Test func downloadsAreSaidAndNothingToFetchIsSaidToo() async {
    let w = World()
    #expect(await w.actions.download([w.row(1), w.row(2, device: true)]))
    #expect(w.toasts.current?.text == "Downloading media")
    #expect(await !w.actions.download([w.row(2, device: true)]))
    #expect(w.toasts.current?.text == "These photos are already on this device")
  }

  @Test func uploadingIsForPhotosTheServerDoesNotHave() async throws {
    let w = World()
    let asked = Shared<[[AssetRef]]>([])
    #expect(await !w.actions.upload([w.row(1)]))
    w.actions.hooks.upload = { refs in asked.change { $0.append(refs) } }
    #expect(await !w.actions.upload([w.row(1)]) && asked.value.isEmpty)
    let here = ViewerRow(ref: try #require(AssetRef(row: RowKey(low: 9), device: DeviceKey("d"))), createdAt: 0)
    #expect(await w.actions.upload([w.row(1), here]))
    #expect(asked.value == [[here.ref]])
    w.actions.hooks.upload = { _ in throw AppError.quota }
    #expect(await !w.actions.upload([here]) && w.toasts.current?.text == "Error occurred")
  }

  @Test func theWebPageIsTheOneOfThePlace() throws {
    let w = World()
    let page = { (surface: ActionSurface) in w.actions.webPage(w.row(1), in: ActionPlace(surface))?.absoluteString }
    #expect(page(.photos) == "https://photos.example.org/photos/\(id(1))")
    #expect(page(.favorites) == "https://photos.example.org/favorites/photos/\(id(1))")
    #expect(page(.trash) == "https://photos.example.org/trash/photos/\(id(1))" && page(.ownAlbum) == page(.photos))
    let here = ViewerRow(ref: try #require(AssetRef(row: RowKey(low: 9), device: DeviceKey("d"))), createdAt: 0)
    #expect(w.actions.webPage(here, in: ActionPlace(.photos)) == nil)
  }

  @Test func theProfilePictureIsSaidToBeSetWhenItIs() async {
    let w = World()
    #expect(await !w.actions.setProfilePicture(Data()))
    w.actions.hooks.setProfilePicture = { _ in throw AppError.unreachable }
    #expect(await !w.actions.setProfilePicture(Data()) && w.toasts.current?.text.contains("Unable") == true)
    w.actions.hooks.setProfilePicture = { _ in }
    #expect(await w.actions.setProfilePicture(Data()) && w.toasts.current?.text == "Profile picture set.")
    #expect(w.felt == [.reject, .confirm])
  }

  @Test func aToastWithUndoStaysLongerAndLongerStillForWhoCannotSeeIt() {
    #expect(Toasts.seconds(hasUndo: false, assisted: false) == 2.5 && Toasts.seconds(hasUndo: true, assisted: false) == 5)
    #expect(Toasts.seconds(hasUndo: true, assisted: true) == 20)
    let toasts = Toasts()
    toasts.say("one")
    let one = toasts.current
    toasts.say("two")
    if let one { toasts.dismiss(one) }
    #expect(toasts.current?.text == "two", "the one that left does not take the next along")
  }
}

/// Locking and unlocking from the viewer and a selection (30.3), as `lock_action_test.dart` has them.
@MainActor struct LockActionTests {
  private func locked(_ w: World, _ n: UInt64, device: Bool = false) -> ViewerRow {
    var row = w.row(n, device: device)
    row.visibility = .locked
    return row
  }

  @Test func aPhotoOnlyOnTheServerIsLockedWithoutAQuestionAndLeavesTheList() async throws {
    let w = World()
    let plan = try w.plan(.lock, [w.row(1), w.row(2, mine: false)])
    #expect(plan.question == nil && plan.mutation == .lock([id(1)]))
    #expect(await w.actions.perform(plan, .action(.lock), on: w.stage))
    #expect(w.server.asked == [.lock([id(1)])] && w.screen.asked.isEmpty)
    #expect(w.stage.events.last == "gone [1] back []", "the selection lets it go once the server took it")
  }

  @Test func whoDeclinesTheQuestionAboutTheCopyLocksNothing() async throws {
    let w = World()
    w.screen.answer = false
    let plan = try w.plan(.lock, [w.row(1, device: true)])
    #expect(plan.mutation == .lock([id(1)], copies: [DeviceKey("d")]) && plan.question?.text == [S.action_remove_copies_alert])
    #expect(await !w.actions.perform(plan, .action(.lock), on: w.stage))
    #expect(w.server.asked.isEmpty && w.stage.events.isEmpty)
  }

  @Test func inTheFolderItUnlocksAndLeavesTheDeviceAlone() throws {
    let w = World()
    let plan = try #require(w.actions.plan(.lock, [locked(w, 1, device: true), locked(w, 2)], in: ActionPlace(.locked)))
    #expect(plan.mutation == .unlock([id(1), id(2)]) && plan.mutation.copies.isEmpty && plan.question == nil)
    // A mixed selection locks what is not locked yet.
    #expect(try w.plan(.lock, [w.row(3), locked(w, 4)]).mutation == .lock([id(3)]))
  }

  @Test func unlockingCanBeTakenBackAndLockingCannot() async throws {
    let w = World()
    w.server.state.withLock { $0.answer = { m in MutationResult(done: m.assets, undo: m == .unlock(m.assets) ? .lock(m.assets) : nil) } }
    let unlock = try #require(w.actions.plan(.lock, [locked(w, 1)], in: ActionPlace(.locked)))
    _ = await w.actions.perform(unlock, .action(.lock), on: w.stage)
    let toast = try #require(w.toasts.current)
    toast.undo?()
    try await eventually { w.server.asked == [.unlock([id(1)]), .lock([id(1)])] }
    _ = await w.actions.perform(try w.plan(.lock, [w.row(2)]), .action(.lock), on: w.stage)
    #expect(w.toasts.current?.undo == nil)
  }
}

/// What is known of the selection while it grows (16.1).
@MainActor struct SelectionFactsTests {
  private func facts(_ w: World) -> SelectionFacts {
    let facts = SelectionFacts(w.library)
    facts.offers = {
      { rows in
        var offer = SelectionOffer()
        offer.menu = Array(repeating: .addTo, count: rows.count)
        return offer
      }
    }
    return facts
  }

  private func keys(_ n: Int64...) -> Set<RowKey> { Set(n.map { RowKey(low: $0) }) }

  private func fill(_ w: World, _ n: UInt64...) {
    for one in n { w.library.state.withLock { $0.rows[RowKey(low: Int64(one))] = w.row(one) } }
  }

  @Test func eachPhotoIsReadOnceAndAnActionAtTheTapHasThem() async throws {
    let w = World(), facts = facts(w)
    fill(w, 1, 2, 3)
    facts.select(keys(1))
    #expect(facts.known(keys(1)) == nil)
    try await eventually { facts.offer.menu.count == 1 }
    facts.select(keys(1, 2))
    try await eventually { facts.offer.menu.count == 2 }
    #expect(facts.known(keys(1, 2))?.count == 2)
    #expect(w.library.state.withLock { $0.reads } == [keys(1), keys(2)])
    facts.select(keys(2))
    try await eventually { facts.offer.menu.count == 1 }
    #expect(w.library.state.withLock { $0.reads }.count == 2)
  }

  @Test func whatWasReadForASelectionThatGrewMeanwhileIsKept() async throws {
    let w = World(), facts = facts(w)
    fill(w, 1, 2)
    w.library.state.withLock { $0.isHeld = true }
    facts.select(keys(1))
    try await eventually { w.library.state.withLock { $0.reads }.count == 1 }
    facts.select(keys(1, 2))
    w.library.state.withLock { $0.isHeld = false }
    try await eventually { facts.offer.menu.count == 2 }
    #expect(facts.isRead && facts.known(keys(1, 2))?.count == 2)
  }

  @Test func anActionWaitsForWhatIsMissingAndGetsWhatIsThere() async {
    let w = World(), facts = facts(w)
    fill(w, 1, 2)
    facts.select(keys(1, 2, 3))
    #expect(Set(await facts.all(keys(1, 2, 3)).map(\.ref.row)) == keys(1, 2), "one is gone")
  }

  @Test func whatItOfferedStaysWhilePhotosFlyAndTheNextSelectionStartsAfresh() async throws {
    let w = World(), facts = facts(w)
    facts.initial = {
      var offer = SelectionOffer()
      offer.bar = [.addTo]
      return offer
    }
    fill(w, 1)
    facts.select(keys(1))
    #expect(facts.offer.bar == [.addTo], "before the first was read")
    try await eventually { facts.offer.menu.count == 1 }
    facts.select([])
    #expect(facts.offer.menu.count == 1)
    facts.select(keys(1))
    #expect(facts.offer.menu.isEmpty && facts.offer.bar == [.addTo])
  }

  /// The bar can show before the selection reaches the facts (a turn of the main queue later, longer under load): it shows
  /// the usual offer then, not an empty one whose one button filled the whole bar and kept that frame for accessibility (B22).
  @Test func theUsualOfferIsReadyBeforeTheFirstSelection() async throws {
    let w = World(), facts = facts(w)
    facts.initial = {
      var offer = SelectionOffer()
      offer.bar = [.addTo]
      return offer
    }
    facts.prime()
    #expect(facts.offer.bar == [.addTo], "before anything was selected")
    fill(w, 1)
    facts.select(keys(1))
    try await eventually { facts.offer.menu.count == 1 }
    facts.prime()
    #expect(facts.offer.menu.count == 1, "a selection's own offer stays")
  }

  @Test func whatWasDoneIsKnownWhenItReturns() async throws {
    let w = World(), facts = facts(w)
    await facts.reread()
    fill(w, 1)
    facts.select(keys(1))
    try await eventually { facts.known(self.keys(1)) != nil }
    var now = w.row(1)
    now.isFavorite = true
    w.library.state.withLock { $0.rows[RowKey(low: 1)] = now }
    await facts.reread()
    #expect(facts.known(keys(1))?.first?.isFavorite == true && facts.isRead)
  }

  @Test func whatChangedElsewhereIsReadAgain() async throws {
    let w = World(), facts = facts(w)
    fill(w, 1)
    facts.select(keys(1))
    try await eventually { facts.known(self.keys(1)) != nil }
    var other = w.row(1)
    other.isFavorite = true
    w.library.state.withLock { $0.rows[RowKey(low: 1)] = other }
    w.library.changed.yield()
    w.library.changed.yield()
    try await eventually { facts.known(self.keys(1))?.first?.isFavorite == true }
  }
}

struct CropFrameTests {
  @Test func theSquareNeverLeavesThePhoto() {
    var frame = CropFrame(width: 400, height: 200)
    #expect(frame.square == CGRect(x: 100, y: 0, width: 200, height: 200))
    frame.move(10_000, 10_000)
    #expect(frame.square == CGRect(x: 200, y: 0, width: 200, height: 200))
    frame.scale(to: 4)
    #expect(frame.side == 50)
    frame.move(-10_000, -10_000)
    #expect(frame.square == CGRect(x: 0, y: 0, width: 50, height: 50))
    frame.scale(to: 99)
    #expect(frame.zoom == CropFrame.most)
    frame.scale(to: 0.1)
    #expect(frame.zoom == 1 && frame.square == CGRect(x: 0, y: 0, width: 200, height: 200))
  }

  @Test func whatIsSentIsOpaqueAndNoLargerThanItHasToBe() throws {
    let context = try #require(CGContext(
      data: nil, width: 3000, height: 2000, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
    context.setFillColor(CGColor(red: 1, green: 0, blue: 0, alpha: 1))
    context.fill(CGRect(x: 0, y: 0, width: 1500, height: 2000))
    let image = try #require(context.makeImage())
    var frame = CropFrame(width: 3000, height: 2000)
    frame.move(-10_000, 0)
    frame.scale(to: 2)
    frame.move(-10_000, 0)
    let data = try #require(frame.jpeg(image))
    let source = try #require(CGImageSourceCreateWithData(data as CFData, nil))
    let sent = try #require(CGImageSourceCreateImageAtIndex(source, 0, nil))
    #expect(sent.width == 1000 && sent.height == 1000 && sent.alphaInfo != .premultipliedLast)
    #expect(CGImageSourceGetType(source) == "public.jpeg" as CFString)
    // Half of it is red, the other half was nothing and is white.
    var all = CropFrame(width: 3000, height: 2000)
    all.scale(to: 1)
    #expect(try #require(all.jpeg(image)).count > 0)
  }
}

@MainActor struct DownloadsModelTests {
  private final class Notices: DownloadNotices {
    var told: [Download] = []
    func ended(_ download: Download) async { told.append(download) }
  }

  @Test func eachThatEndsIsToldOnceAndAgainWhenItIsTriedAgain() async throws {
    let loads = World.Loads(), notices = Notices()
    let model = DownloadsModel(loads, notices: notices)
    let running = Task { await model.run() }
    defer { running.cancel() }
    let one = { (state: Download.State) in Download(id: id(1), name: "a", state: state) }
    loads.all.set([one(.running(0.5))])
    try await eventually { model.isRunning }
    loads.all.set([one(.failed(.offline))])
    try await eventually { notices.told.map(\.state) == [.failed(.offline)] }
    loads.all.set([one(.failed(.offline)), Download(id: id(2), name: "b", state: .waiting)])
    try await eventually { model.all.count == 2 }
    loads.all.set([one(.waiting)])
    try await eventually { model.all.count == 1 }
    loads.all.set([one(.saved)])
    try await eventually { notices.told.map(\.state) == [.failed(.offline), .saved] }
    #expect(!model.isRunning)
  }

  @Test func everyProblemHasWordsOfItsOwn() {
    #expect(Set(DownloadProblem.allCases.map { DownloadsModel.text($0, english) }).count == DownloadProblem.allCases.count)
  }
}

/// A value of a test that its closures read and write.
final class Shared<T: Sendable>: Sendable {
  private let box: Mutex<T>
  init(_ value: T) { box = Mutex(value) }
  var value: T { box.withLock { $0 } }
  func change(_ change: (inout T) -> Void) { box.withLock { change(&$0) } }
}
