import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIDesign
import UIMotion
@testable import FeatureEditor

/// A server for the editor: it holds a photo's edits, adjustment and trim, answers as told, and says when its edited files
/// are ready.
final class EditorServerFake: EditorServer, EditReadiness, EditorPictures, VideoFrames {
  struct State {
    var asset: EditableAsset
    var edits = EditList([])
    var adjust = ImageAdjust.neutral
    var support = AdjustSupport()
    /// Near where the photo is on the left half, or none.
    var depth: CGImage? = EditorFixtures.depth()
    var faces: [UnitRect] = []
    /// The two eyes of each face.
    var eyes: [[Double]] = []
    var trim: TrimRead?
    /// Nil on a server that keeps no drawings.
    var markup: MarkupRead?
    var sentMarkup: MarkupUpload?
    var editable: Set<RemoteId> = []
    /// Whether a copy comes into a stack with its original.
    var stacks = true
    var editsOf: [RemoteId: EditList] = [:]
    var refuse: [String: AppError] = [:]
    var calls: [String] = []
    /// Ready events are sent after each change unless held.
    var holdReady = false
    var listeners: [AsyncStream<RemoteId>.Continuation] = []
  }

  let state: Mutex<State>
  init(_ asset: EditableAsset) { state = Mutex(State(asset: asset)) }

  var calls: [String] { state.withLock { $0.calls } }
  func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }

  private func call(_ text: String) throws {
    try state.withLock { s in
      s.calls.append(text)
      if let e = s.refuse[String(text.prefix { $0 != " " })] { throw e }
    }
  }

  private func changed(_ id: RemoteId) {
    let (hold, listeners) = state.withLock { ($0.holdReady, $0.listeners) }
    if !hold { for l in listeners { l.yield(id) } }
  }

  func sendReady(_ id: RemoteId) { for l in state.withLock({ $0.listeners }) { l.yield(id) } }

  func asset(_ id: RemoteId) async throws -> EditableAsset {
    try call("asset")
    return state.withLock { $0.asset }
  }

  func edits(_ id: RemoteId) async throws -> EditList {
    try call("edits")
    return state.withLock { $0.editsOf[id] ?? $0.edits }
  }

  func setEdits(_ id: RemoteId, _ edits: [AssetEdit]) async throws {
    try call("setEdits \(edits)")
    state.withLock { $0.edits = EditList(edits) }
    changed(id)
  }

  func removeEdits(_ id: RemoteId) async throws {
    try call("removeEdits")
    state.withLock { $0.edits = EditList([]) }
    changed(id)
  }

  func adjust(_ id: RemoteId) async throws -> AdjustRead {
    try call("adjust")
    return state.withLock { AdjustRead($0.adjust, support: $0.support) }
  }

  func setAdjust(_ id: RemoteId, _ adjust: ImageAdjust, _ support: AdjustSupport) async throws {
    try call("setAdjust \(Int(adjust.exposure))")
    state.withLock { $0.adjust = adjust }
    changed(id)
  }

  func removeAdjust(_ id: RemoteId) async throws {
    try call("removeAdjust")
    state.withLock { $0.adjust = .neutral }
    changed(id)
  }

  func markup(_ id: RemoteId) async throws -> MarkupRead? {
    try call("markup")
    return state.withLock { $0.markup }
  }

  func setMarkup(_ id: RemoteId, _ markup: MarkupUpload) async throws {
    try call("setMarkup \(markup.marks.count)")
    state.withLock { ($0.markup, $0.sentMarkup) = (MarkupRead(markup.marks), markup) }
    changed(id)
  }

  func removeMarkup(_ id: RemoteId) async throws {
    try call("removeMarkup")
    state.withLock { $0.markup = MarkupRead() }
    changed(id)
  }

  func saveCopy(
    _ id: RemoteId, _ edits: [AssetEdit], _ adjust: ImageAdjust?, _ support: AdjustSupport, _ markup: MarkupUpload?
  ) async throws -> EditCopy {
    state.withLock { $0.sentMarkup = markup }
    try call("saveCopy \(edits) \(adjust.map { "\(Int($0.exposure))" } ?? "none")")
    return EditCopy(id: EditorFixtures.other, isStacked: state.withLock { $0.stacks })
  }

  func faces(_ id: RemoteId) async throws -> [UnitRect] {
    try call("faces")
    return state.withLock { $0.faces }
  }

  func eyes(_ id: RemoteId) async throws -> [[Double]] {
    try call("eyes")
    return state.withLock { $0.eyes }
  }

  func depth(_ id: RemoteId) async throws -> CGImage {
    try call("depth")
    guard let map = state.withLock({ $0.depth }) else { throw AppError.unreachable }
    return map
  }

  func trim(_ id: RemoteId) async throws -> TrimRead? {
    try call("trim")
    return state.withLock { $0.trim }
  }

  func setTrim(_ id: RemoteId, start: Double, end: Double) async throws {
    try call("setTrim \(start) \(end)")
    changed(id)
  }

  func removeTrim(_ id: RemoteId) async throws {
    try call("removeTrim")
    changed(id)
  }

  func editable(_ ids: [RemoteId]) async throws -> Set<RemoteId> {
    try call("editable \(ids.count)")
    return state.withLock { $0.editable }.intersection(ids)
  }

  func edited() -> AsyncStream<RemoteId> {
    let (stream, continuation) = AsyncStream<RemoteId>.makeStream()
    state.withLock { $0.listeners.append(continuation) }
    return stream
  }

  func original(_ id: RemoteId, longest: Int) async throws -> CGImage {
    try call("picture")
    return EditorFixtures.image(4, 3)
  }

  func frames(_ id: RemoteId, at times: [Double], height: Int) async throws -> [CGImage?] { times.map { _ in nil } }
}

/// Gives up after two seconds, so a broken wait fails instead of hanging.
@MainActor func until(_ condition: () -> Bool) async {
  for _ in 0..<2000 {
    if condition() { return }
    try? await Task.sleep(for: .milliseconds(1))
  }
  Issue.record("never came")
}

enum EditorFixtures {
  static let me = RemoteId(high: 1, low: 1)
  static let other = RemoteId(high: 2, low: 2)
  static let photo = RemoteId(high: 4, low: 4)

  static func image(_ w: Int, _ h: Int) -> CGImage {
    let ctx = CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    ctx.setFillColor(red: 0.5, green: 0.2, blue: 0.1, alpha: 1)
    ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
    return ctx.makeImage()!
  }

  /// 200 on the left half, 50 on the right.
  static func depth() -> CGImage { grey((0..<32).map { $0 % 8 < 4 ? 200 : 50 }, 8, 4) }

  static func grey(_ values: [UInt8], _ w: Int, _ h: Int) -> CGImage {
    CGImage(
      width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(),
      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: CGDataProvider(data: Data(values) as CFData)!,
      decode: nil, shouldInterpolate: false, intent: .defaultIntent)!
  }

  static func asset(_ kind: EditorFacts.Kind = .image, owner: RemoteId? = me, canEdit: Bool? = nil, seconds: Double? = nil) -> EditableAsset {
    EditableAsset(id: photo, kind: kind, owner: owner, canEdit: canEdit, size: PixelSize(width: 400, height: 300), durationSeconds: seconds)
  }

  final class Flags: @unchecked Sendable {
    var offline = false
    var makesDepth = true
    var support = EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true)
    var felt: [Haptic] = []
  }

  @MainActor static func services(_ server: EditorServerFake, _ flags: Flags = Flags(), wait: Duration = .seconds(2)) -> (EditorServices, Toasts) {
    let toasts = Toasts()
    var s = EditorServices(
      server: server, readiness: server, pictures: server, frames: server, strings: StringCatalog.shared.strings(.english), toasts: toasts)
    s.user = { me }
    s.support = { flags.support }
    s.makesDepth = { flags.makesDepth }
    s.isOffline = { flags.offline }
    s.feel = { flags.felt.append($0) }
    s.readyWait = wait
    return (s, toasts)
  }
}

/// The editor's rules: existing edits are read when it opens; a save waits for the server and then for its edited
/// files; a refusal claims nothing and keeps the draft; offline nothing is sent; leaving with changes asks.
@MainActor struct EditorModelTests {
  typealias F = EditorFixtures

  func opened(_ server: EditorServerFake, _ flags: F.Flags = F.Flags(), wait: Duration = .seconds(2)) async -> (EditorModel, Toasts) {
    let (services, toasts) = F.services(server, flags, wait: wait)
    let model = EditorModel(services, id: F.photo)
    await model.load()
    return (model, toasts)
  }

  @Test func whatTheServerHoldsIsWhatOpens() async {
    let server = EditorServerFake(F.asset())
    server.set {
      $0.edits = EditList([.crop(PixelRect(x: 10, y: 20, width: 100, height: 50)), .rotate(90)])
      $0.adjust = ImageAdjust(exposure: 30)
    }
    let (m, _) = await opened(server)
    #expect(m.phase == .ready && m.tool == .transform)
    #expect(m.transform?.edits == [.crop(PixelRect(x: 10, y: 20, width: 100, height: 50)), .rotate(90)])
    #expect(m.adjust == ImageAdjust(exposure: 30))
    #expect(!m.hasChanges, "opening is no change")
    #expect(m.tools == [.looks: .hidden, .transform: .available, .adjust: .available, .portrait: .hidden, .lenses: .hidden, .markup: .hidden, .trim: .hidden], "an older server knows no looks")
  }

  @Test func anEditThisAppCannotSendBackTurnsCropOff() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.edits = EditList([.rotate(90)], hasUnknown: true) }
    let (m, _) = await opened(server)
    #expect(m.hasUnknownEdits && m.tools[.transform] == .hidden && m.tool == .adjust)
    var old = F.Flags()
    old.support = EditorSupport(edits: true)
    let (n, _) = await opened(server, old)
    #expect(n.phase == .unsupported(S.editor_unknown_edits), "without the adjustment nothing is left")
  }

  @Test func whoMayEditIsTheServersAnswer() async {
    let editor = EditorServerFake(F.asset(owner: F.other, canEdit: true))
    #expect(await opened(editor).0.phase == .ready, "a space's editor")
    let viewer = EditorServerFake(F.asset(owner: F.other, canEdit: false))
    #expect(await opened(viewer).0.phase == .unsupported(S.editor_unsupported))
    let stock = EditorServerFake(F.asset(owner: F.other))
    #expect(await opened(stock).0.phase == .unsupported(S.editor_unsupported), "without an answer only the owner")
    let live = EditorServerFake(F.asset(.motion))
    #expect(await opened(live).0.phase == .unsupported(S.editor_unsupported))
  }

  @Test func aTrimmedVideoOpensOnTheWholeOriginal() async {
    let server = EditorServerFake(F.asset(.video, seconds: 1.5))
    server.set { $0.trim = TrimRead(start: 2, end: 3.5, originalDuration: 9) }
    let (m, _) = await opened(server)
    #expect(m.phase == .ready && m.tool == .trim)
    #expect(m.trim == TrimRange(duration: 9, start: 2, end: 3.5))
    #expect(!server.calls.contains("picture"), "a video needs no photo")
  }

  @Test func aSaveWaitsForTheServerThenItsFiles() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.holdReady = true }
    let flags = F.Flags()
    let (m, toasts) = await opened(server, flags, wait: .seconds(30))
    var closed = false
    m.onClose = { closed = true }
    m.transform?.rotate(clockwise: true)
    m.adjust.exposure = 20
    let saving = Task { await m.save() }
    // The adjustment goes first and the crop waits for its files.
    await until { server.calls.contains("setAdjust 20") }
    try? await Task.sleep(for: .milliseconds(50))
    #expect(!server.calls.contains { $0.hasPrefix("setEdits") })
    #expect(m.isSaving && !closed && toasts.current == nil, "nothing claims success before the server")
    server.sendReady(F.photo)
    await until { server.calls.contains { $0.hasPrefix("setEdits") } }
    try? await Task.sleep(for: .milliseconds(50))
    #expect(!closed, "and the last one's files too")
    server.sendReady(F.photo)
    #expect(await saving.value)
    #expect(closed && toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_edits_applied_success))
    #expect(flags.felt.last == .confirm)
  }

  @Test func aServerWithoutEventsClosesAfterItsWait() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.holdReady = true }
    let (m, _) = await opened(server, wait: .milliseconds(50))
    var closed = false
    m.onClose = { closed = true }
    m.adjust.saturation = -40
    #expect(await m.save())
    #expect(closed)
  }

  @Test func aRefusalClaimsNothingAndKeepsTheDraft() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.refuse["setEdits"] = .validation("Crop parameters are out of bounds") }
    let flags = F.Flags()
    let (m, toasts) = await opened(server, flags)
    var closed = false
    m.onClose = { closed = true }
    m.adjust.contrast = 10
    m.transform?.flip(.vertical)
    #expect(await m.save() == false)
    #expect(!closed && m.hasChanges && m.transform?.turn.edits == [.mirror(.horizontal), .rotate(180)])
    #expect(!m.adjustChanged, "what the server took is the base now")
    #expect(m.transformChanged)
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_edits_applied_error))
    #expect(flags.felt.last == .reject)
  }

  @Test func offlineNothingIsSent() async {
    let server = EditorServerFake(F.asset())
    let flags = F.Flags()
    let (m, toasts) = await opened(server, flags)
    m.adjust.exposure = 5
    flags.offline = true
    #expect(!m.canSave)
    #expect(await m.save() == false)
    #expect(!server.calls.contains { $0.hasPrefix("set") })
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.offline))
  }

  @Test func resetSavedRemovesEverything() async {
    let video = EditorServerFake(F.asset(.video, seconds: 3))
    video.set { $0.trim = TrimRead(start: 1, end: 3, originalDuration: 8) }
    let (v, _) = await opened(video, wait: .milliseconds(10))
    v.reset()
    #expect(await v.save())
    #expect(video.calls.last == "removeTrim")

    let photo = EditorServerFake(F.asset())
    photo.set {
      $0.edits = EditList([.rotate(180)])
      $0.adjust = ImageAdjust(invert: true)
    }
    let (p, _) = await opened(photo, wait: .milliseconds(10))
    #expect(p.canReset)
    p.reset()
    #expect(!p.canReset && p.hasChanges)
    #expect(await p.save())
    #expect(Array(photo.calls.suffix(2)) == ["removeAdjust", "removeEdits"])
  }

  // MARK: A server that knows looks and straightening

  private func modern(_ change: (inout EditorServerFake.State) -> Void = { _ in }) -> EditorServerFake {
    let server = EditorServerFake(F.asset())
    server.set {
      $0.support = AdjustSupport(looks: true, straighten: true)
      change(&$0)
    }
    return server
  }

  @Test func looksComeFirstWhereTheServerKnowsThem() async {
    let (m, _) = await opened(modern())
    #expect(m.tool == .looks && m.tools[.looks] == .available && m.support.straighten)
    #expect(m.look == nil && m.isOriginal && !m.hasChanges)
    #expect(await m.lookPictures().count == Look.allCases.count + 1)
  }

  @Test func aLookReplacesTheColoursAndASliderEndsIt() async {
    let (m, _) = await opened(modern { $0.adjust = ImageAdjust(exposure: 30, invert: true, straighten: 2) })
    m.choose(.film)
    #expect(m.look == .film && m.adjust == ImageAdjust(straighten: 2).colours(of: Look.film.adjust(strength: 100, invert: true)))
    m.choose(.film, strength: 50.4)
    #expect(m.lookStrength == 50 && m.adjust[.fade] == 17)
    m.set(.fade, 17)
    #expect(m.look == .film, "nothing moved")
    m.set(.fade, 40.2)
    #expect(m.look == nil && m.adjust[.fade] == 40)
    m.choose(nil)
    #expect(m.adjust == ImageAdjust(invert: true, straighten: 2) && m.isOriginal)
  }

  @Test func autoWorksOutValuesAndKeepsThePhotoStraight() async {
    let (m, _) = await opened(modern { $0.adjust = ImageAdjust(straighten: -4) })
    m.applyAuto()
    #expect(!m.isOriginal && m.look == nil && m.adjust.straighten == -4)
    #expect(m.adjust[.exposure] > 0, "the photo is a dark brown")
  }

  @Test func straighteningFollowsWhatIsSeen() async {
    let (m, _) = await opened(modern())
    m.shownDegrees = 3.14
    #expect(m.adjust.straighten == 3.1 && m.shownDegrees == 3.1)
    m.transform?.flip(.horizontal)
    #expect(m.shownDegrees == -3.1, "mirrored it leans the other way")
    m.shownDegrees = 5
    #expect(m.adjust.straighten == -5)
    await m.straightenAutomatically()
    #expect(m.straightened == .unclear && m.adjust.straighten == -5, "one colour has no horizon")
    m.shownDegrees = 0
    #expect(m.straightened == nil && m.adjust.isNeutral)
  }

  /// The photo has a portrait blur or whatever a later web editor set: putting this app's sliders back leaves it alone.
  @Test func zerosAreSentAndOnlyAResetRemoves() async {
    let server = modern { $0.adjust = ImageAdjust(exposure: 30) }
    let (m, _) = await opened(server, wait: .milliseconds(10))
    m.set(.exposure, 0)
    #expect(await m.save())
    #expect(server.calls.last == "setAdjust 0")
    let (n, _) = await opened(modern { $0.adjust = ImageAdjust(exposure: 30) }, wait: .milliseconds(10))
    n.reset()
    #expect(await n.save())
    #expect((n.services.server as? EditorServerFake)?.calls.last == "removeAdjust")
  }

  @Test func newValuesAfterAResetDoNotKeepWhatThisAppDoesNotKnow() async {
    let server = modern {
      $0.support.hasMore = true
      $0.edits = EditList([.rotate(90)])
    }
    let (m, _) = await opened(server, wait: .milliseconds(10))
    m.reset()
    m.set(.contrast, 12)
    #expect(await m.save())
    #expect(server.calls.suffix(3) == ["removeAdjust", "setAdjust 0", "removeEdits"])
  }

  // MARK: Save a copy

  private func copying() -> F.Flags {
    let flags = F.Flags()
    flags.support.copies = true
    return flags
  }

  @Test func aCopyIsMadeOfTheDraftAndThePhotoKeepsItsEdits() async {
    let server = modern {
      $0.edits = EditList([.rotate(90)])
      $0.adjust = ImageAdjust(exposure: 30)
    }
    let flags = copying()
    let (m, toasts) = await opened(server, flags)
    var closed = false
    m.onClose = { closed = true }
    #expect(m.canSaveCopy && !m.canSave, "also of edits that are saved already")
    m.set(.exposure, 40)
    #expect(await m.saveCopy())
    #expect(server.calls.last == "saveCopy \([AssetEdit.rotate(90)]) 40")
    #expect(!server.calls.contains { $0.hasPrefix("set") || $0.hasPrefix("remove") }, "the photo itself is left alone")
    #expect(closed && flags.felt.last == .confirm)
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_save_copy_stacked))
  }

  @Test func aCopyOfSomeoneElsesPhotoIsNotInAStack() async {
    let server = EditorServerFake(F.asset(owner: F.other, canEdit: true))
    server.set { $0.stacks = false }
    let (m, toasts) = await opened(server, copying())
    m.transform?.flip(.horizontal)
    #expect(await m.saveCopy())
    #expect(server.calls.last == "saveCopy \([AssetEdit.mirror(.horizontal)]) none", "untouched colours are not sent")
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_save_copy_success))
  }

  @Test func aCopyIsOfferedOnlyWhereItCanBeMade() async {
    let edited = modern { $0.adjust = ImageAdjust(exposure: 30) }
    #expect(await !opened(edited).0.offersCopy, "an older server says nothing of copies")
    let untouched = await opened(modern(), copying()).0
    #expect(untouched.offersCopy && !untouched.canSaveCopy, "nothing was changed")
    #expect(await untouched.saveCopy() == false)
    let video = EditorServerFake(F.asset(.video, seconds: 9))
    #expect(await !opened(video, copying()).0.offersCopy)
    // The copy would come without the edit this app cannot send.
    let unknown = modern {
      $0.edits = EditList([.rotate(90)], hasUnknown: true)
      $0.adjust = ImageAdjust(exposure: 30)
    }
    #expect(await !opened(unknown, copying()).0.offersCopy)
    let flags = copying()
    let away = await opened(edited, flags).0
    flags.offline = true
    #expect(!away.canSaveCopy)
    #expect(await away.saveCopy() == false)
    #expect(!edited.calls.contains { $0.hasPrefix("saveCopy") })
  }

  /// The photo also holds values of a newer server.
  @Test func aCopyKeepsWhatThisAppDoesNotKnow() async {
    func newer() -> EditorServerFake {
      modern {
        $0.support.hasMore = true
        $0.edits = EditList([.rotate(90)])
        $0.adjust = ImageAdjust(exposure: 30)
      }
    }
    let kept = newer()
    let (m, _) = await opened(kept, copying())
    m.set(.exposure, 0)
    #expect(await m.saveCopy())
    #expect(kept.calls.last == "saveCopy \([AssetEdit.rotate(90)]) 0", "zeros are sent, so the rest stays")

    let (n, _) = await opened(newer(), copying())
    n.reset()
    n.transform?.flip(.horizontal)
    #expect(n.canSaveCopy)
    n.set(.contrast, 12)
    #expect(!n.canSaveCopy, "new values would bring back what the reset took away")
    n.set(.contrast, 0)
    #expect(await n.saveCopy())
    #expect((n.services.server as? EditorServerFake)?.calls.last == "saveCopy \([AssetEdit.mirror(.horizontal)]) none")
  }

  @Test func aRefusedCopyKeepsTheDraft() async {
    let server = modern()
    server.set { $0.refuse["saveCopy"] = .validation("Not today") }
    let flags = copying()
    let (m, toasts) = await opened(server, flags)
    var closed = false
    m.onClose = { closed = true }
    m.choose(.film)
    #expect(await m.saveCopy() == false)
    #expect(!closed && !m.isSaving && m.hasChanges && m.canSaveCopy && flags.felt.last == .reject)
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_save_copy_error))
  }

  @Test func theGuideIsKeptWhenItChanges() async {
    var kept: [String] = []
    var (services, _) = F.services(modern())
    services.cropGuide = { CropGuideChoice(.golden) }
    services.keepCropGuide = { kept.append($0.text) }
    let m = EditorModel(services, id: F.photo)
    #expect(m.guide.guide == .golden && kept.isEmpty)
    m.guide.guide = .spiral
    #expect(kept == ["spiral 0"])
  }

  @Test func leavingWithChangesAsks() async {
    let (m, _) = await opened(EditorServerFake(F.asset()))
    var closed = 0
    m.onClose = { closed += 1 }
    m.close()
    #expect(closed == 1, "nothing changed: it just closes")
    m.transform?.choose(.r1x1)
    m.close()
    #expect(m.asksToDiscard && closed == 1)
    m.discard()
    #expect(closed == 2 && !m.asksToDiscard)
  }

  @Test func aFailedReadCanBeTriedAgain() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.refuse["asset"] = .unreachable }
    let (m, _) = await opened(server)
    #expect(m.phase == .failed)
    server.set { $0.refuse = [:] }
    await m.load()
    #expect(m.phase == .ready)
  }
}
