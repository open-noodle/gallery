import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIDesign
import UIEditing
import UIMotion

/// One photo or video being edited. Everything is the server's: the edits it holds are read when the editor opens,
/// a save waits for its answer and then for its edited files, and a refusal leaves the photo as the server
/// has it while the draft stays to be tried again.
///
/// A photo that is edited on this device (`EditPlace.device`) is read from the photo library instead, and a save adds another
/// photo to it.
@MainActor @Observable public final class EditorModel {
  public enum Phase: Equatable, Sendable {
    case loading
    /// Reading failed; it can be tried again.
    case failed
    /// Nothing here can be edited, and why.
    case unsupported(StringKey)
    case ready
  }

  /// The two eyes of every face, the largest first.
  public enum LensFaces: Equatable, Sendable { case unknown, looking, found([[Double]]), failed }

  public enum Depth: Equatable, Sendable { case none, loading, ready(DepthMap), failed }

  /// Where the photo was tapped, on it as it is seen, 0 to 1. Each tap is another one.
  public struct Tapped: Equatable, Sendable {
    public let place: UnitPoint2
    public let count: Int
  }

  /// What Auto-straighten has to say when it moves nothing.
  public enum Straightened: Equatable, Sendable { case already, unclear }

  @ObservationIgnored public let services: EditorServices
  /// Nil for a photo that is edited on this device.
  public let id: RemoteId?
  public let photo: PhotoHere?
  /// Its file, as it was when the editor opened.
  @ObservationIgnored private var file: Data?
  public private(set) var phase = Phase.loading
  public private(set) var tools: [EditorTool: ToolState] = [:]
  public var tool = EditorTool.transform {
    didSet {
      if isHeld { hold(false) }
      if tool != oldValue { markup.showLenses(tool == .lenses) }
    }
  }
  public private(set) var asset: EditableAsset?
  /// The photo without its edits.
  public private(set) var picture: CGImage?

  public private(set) var transformBase: TransformDraft?
  public var transform: TransformDraft? { didSet { changed() } }
  /// The server holds an edit this app cannot send back; crop, rotate and mirror stay off so it is kept.
  public private(set) var hasUnknownEdits = false
  public private(set) var adjustBase = ImageAdjust.neutral
  public var adjust = ImageAdjust.neutral { didSet { changed() } }
  /// Which of its values the server knows; the controls of the others are hidden.
  public private(set) var support = AdjustSupport()
  /// The look the colours are, until one of them is moved by hand.
  public private(set) var look: Look?
  public private(set) var lookStrength = 100.0
  public private(set) var depth = Depth.none
  /// What stays sharp and is lit until someone chooses.
  public private(set) var aim: PortraitAim?
  public private(set) var tapped: Tapped?
  public var showsDepth = false
  /// A smaller copy, which a blur is drawn on while a slider moves.
  @ObservationIgnored private(set) var draft: CGImage?
  /// Faces are found on the edited photo, so they are only where the original has them without a crop, turn or straightening.
  private var facesFit = false
  /// What is drawn on the photo, with its tools.
  @ObservationIgnored public let drawing: MarkupTools
  public var markup: MarkupDraft {
    get { drawing.draft }
    set { drawing.draft = newValue }
  }
  public private(set) var markupBase: [MarkupMark] = []
  /// The server holds a mark this app cannot draw; the drawing stays the server's.
  public private(set) var hasUnknownMarks = false
  public private(set) var lensFaces = LensFaces.unknown
  /// The lens that was chosen while the faces are still looked for.
  public private(set) var waitingLens: LensId?
  /// What a lens with words says: when the photo was taken, until someone changes it.
  public private(set) var lensText = ""
  /// Reset takes away what the server holds, also values this app does not know.
  private var wasReset = false
  /// Small copies of the untouched photo, for Auto, the looks' pictures and finding a horizon.
  @ObservationIgnored private var sample: PixelSample?
  @ObservationIgnored private var levelSample: PixelSample?
  /// The next drag over the photo draws the crop.
  public var isDrawing = false
  /// The straighten slider is held, which is when lines to compare with help most.
  public var isStraightening = false { didSet { hold(isStraightening) } }
  public private(set) var straightened: Straightened?
  public var guide: CropGuideChoice { didSet { if guide != oldValue { services.keepCropGuide(guide) } } }
  public private(set) var trimBase: TrimRange?
  public var trim: TrimRange? {
    didSet {
      defer { changed() }
      // The preview shows the frame of the handle that moved.
      guard let trim, let oldValue else { return }
      if trim.start != oldValue.start { focus = trim.start } else if trim.end != oldValue.end { focus = trim.end }
    }
  }
  /// The second of the original the trim preview shows.
  public var focus = 0.0

  /// Every step since the editor opened, to go back to. It goes when the editor closes.
  public private(set) var history = EditHistory(EditDraft())
  public var showsHistory = false
  /// Off while something other than the user changes the draft.
  @ObservationIgnored private var isRecording = false
  /// A finger is on a slider or a handle: its whole way is one step.
  @ObservationIgnored private var isHeld = false
  /// The drawing's step that the shown one was made of, which can go on.
  @ObservationIgnored private var drawnStep: Int?

  /// The histogram, and the colours that are taken out of the photo on screen while it shows. None of it is saved.
  public var showsTones = false
  public var toneView = ToneView.colors
  public private(set) var hiddenTones: Set<ToneChannel> = []

  public private(set) var isSaving = false
  /// Leaving with unsaved changes asks first.
  public var asksToDiscard = false
  /// Told when the editor is done: saved, discarded or left without changes.
  @ObservationIgnored public var onClose: @MainActor () -> Void = {}

  public init(_ services: EditorServices, id: RemoteId) {
    self.services = services
    self.id = id
    photo = nil
    guide = services.cropGuide()
    drawing = Self.tools(services)
    drawing.place = { [unowned self] in markupPlace }
    drawing.onChange = { [weak self] in self?.drew() }
  }

  public init(_ services: EditorServices, photo: PhotoHere) {
    self.services = services
    id = nil
    self.photo = photo
    guide = services.cropGuide()
    drawing = Self.tools(services)
    drawing.place = { [unowned self] in markupPlace }
    drawing.onChange = { [weak self] in self?.drew() }
  }

  private static func tools(_ services: EditorServices) -> MarkupTools {
    MarkupTools(hasMagnifier: true, kept: services.markup, strings: services.strings, feel: services.feel)
  }

  /// What a save does to a photo that is edited on this device.
  public var notes: [StringKey] {
    guard let photo else { return [] }
    return [photo.isOnServer ? S.editor_device_offline_note : S.editor_device_only_note] + (photo.isLive ? [S.editor_device_still_note] : [])
  }

  var strings: Strings { services.strings }

  // MARK: Reading

  public func load() async {
    phase = .loading
    if let photo { return await load(photo) }
    guard let id else { return }
    let server = services.server, support = services.support()
    do {
      let a = try await server.asset(id)
      asset = a
      // The length of the original decides whether it can be trimmed; the asset's is the trimmed one.
      let trimmed = a.kind == .video && support.trim ? try await server.trim(id) : nil
      var facts = EditorFacts(
        kind: a.kind, isOwner: a.owner != nil && a.owner == services.user(), serverSaysEditable: a.canEdit,
        durationSeconds: trimmed?.originalDuration ?? a.durationSeconds)
      facts.isTrashed = a.isTrashed
      facts.isLocked = a.isLocked
      facts.isReadOnly = services.isReadOnly()
      var offered = editorTools(facts, support)
      // Without a size nothing can be cropped, and the server refuses the edit.
      if a.size.isEmpty { offered[.transform] = .hidden }
      if offered[.transform] != .hidden || offered[.adjust] != .hidden {
        let pictures = services.pictures
        let crops = offered[.transform] != .hidden, colors = offered[.adjust] != .hidden
        async let list = crops ? server.edits(id) : nil
        async let colours = colors ? server.adjust(id) : nil
        async let drawn = colors ? server.markup(id) : nil
        async let own: Void? = colors ? drawing.own?.load() : nil
        async let image = pictures.original(id, longest: 2048)
        if let list = try await list {
          hasUnknownEdits = list.hasUnknown
          if list.hasUnknown { offered[.transform] = .hidden } else { transformBase = TransformDraft(size: a.size, edits: list.edits) }
        }
        let read = try await colours ?? AdjustRead()
        adjustBase = read.adjust
        self.support = read.support
        if read.support.looks { offered[.looks] = offered[.adjust] }
        // A photo that has a portrait keeps its tab, also where no new depth maps are made.
        if read.support.portrait, services.makesDepth() || read.adjust.portrait.isActive { offered[.portrait] = offered[.adjust] }
        let marks = try await drawn
        (markupBase, hasUnknownMarks) = (marks?.marks ?? [], marks?.hasUnknown ?? false)
        await keep(marks?.pictures ?? [:])
        await own
        // Without the photo's size its pictures cannot be drawn.
        if marks != nil, !hasUnknownMarks, !a.size.isEmpty {
          offered[.markup] = offered[.adjust]
          // It came with the uploaded stickers.
          if drawing.own?.isKnown ?? false { offered[.lenses] = offered[.adjust] }
        }
        lensText = markupBase.first { $0.kind == .lens }?.text ?? time(a.takenHere, .gmt)
        facesFit = transformBase?.isNeutral ?? false && read.adjust.straighten == 0
        let loaded = try await image
        picture = loaded
        await takeSamples(of: loaded, wantsDraft: offered[.portrait, default: .hidden] != .hidden)
      }
      if offered[.trim] != .hidden {
        let whole = trimmed?.originalDuration ?? a.durationSeconds ?? 0
        trimBase = TrimRange(duration: whole, start: trimmed?.start ?? 0, end: trimmed?.end)
      }
      begin(offered)
      guard let first = [EditorTool.looks, .transform, .adjust, .trim].first(where: { offered[$0] != .hidden }) else {
        phase = .unsupported(hasUnknownEdits ? S.editor_unknown_edits : S.editor_unsupported)
        return
      }
      tool = first
      phase = .ready
      // A saved blur shows at once, before anyone looks at its tab.
      if adjust.portrait.isActive { Task { await loadDepth() } }
    } catch {
      phase = .failed
    }
  }

  /// A sticker without its picture cannot be drawn again, so nothing is.
  private func keep(_ pictures: [String: Data]) async {
    await Task.detached { for (id, data) in pictures { StickerPictures.shared.add(data, as: id) } }.value
    if markupBase.contains(where: { $0.kind == .picture && $0.picture.flatMap { StickerPictures.shared[$0] } == nil }) { hasUnknownMarks = true }
  }

  private func time(_ taken: Date?, _ zone: TimeZone) -> String {
    var style = Date.FormatStyle(date: .omitted, time: .shortened, locale: strings.locale.locale)
    style.timeZone = zone
    return taken?.formatted(style) ?? ""
  }

  private func takeSamples(of loaded: CGImage, wantsDraft: Bool) async {
    (sample, levelSample, draft) = await Task.detached {
      (
        PixelSample(loaded, longest: 200), PixelSample(loaded, longest: 320),
        wantsDraft ? PixelSample(loaded, longest: 640)?.picture : nil
      )
    }.value
  }

  /// The draft starts at what was read.
  private func begin(_ offered: [EditorTool: ToolState]) {
    isRecording = false
    transform = transformBase
    adjust = adjustBase
    markup = MarkupDraft(markupBase)
    trim = trimBase
    look = nil
    lookStrength = 100
    wasReset = false
    straightened = nil
    isDrawing = false
    (depth, aim, tapped, showsDepth) = (.none, nil, nil, false)
    tools = offered
    (isHeld, drawnStep, showsHistory, hiddenTones) = (false, nil, false, [])
    (lensFaces, waitingLens) = (.unknown, nil)
    history = EditHistory(shown)
    isRecording = true
  }

  /// A photo of this device, with every tool that needs no server.
  private func load(_ photo: PhotoHere) async {
    guard let device = services.device else {
      phase = .unsupported(S.editor_unsupported)
      return
    }
    do {
      let data = try await device.file(photo.key)
      let read = await Task.detached { DeviceCopy.size(data).flatMap { size in DeviceCopy.picture(data, longest: 2048).map { (size, $0) } } }.value
      guard let (size, loaded) = read else {
        phase = .unsupported(S.editor_unsupported)
        return
      }
      file = data
      picture = loaded
      transformBase = TransformDraft(size: size)
      support = AdjustSupport(looks: true, straighten: true)
      lensText = time(photo.taken, .current)
      await takeSamples(of: loaded, wantsDraft: false)
      var facts = EditorFacts(kind: .image, isOnServer: false, isOwner: true)
      facts.isOnDevice = true
      facts.isReadOnly = services.isReadOnly()
      begin(editorTools(facts, .none))
      tool = .looks
      phase = tools.offersAny ? .ready : .unsupported(S.editor_unsupported)
    } catch {
      phase = .failed
    }
  }

  // MARK: What changed

  var transformChanged: Bool {
    guard let now = transform, let was = transformBase else { return false }
    return !now.isSame(as: was)
  }

  var adjustChanged: Bool {
    tools[.adjust, default: .hidden] != .hidden && (adjust != adjustBase || wasReset && support.hasMore)
  }

  var trimChanged: Bool {
    guard let now = trim, let was = trimBase else { return false }
    return abs(now.start - was.start) > 0.001 || abs(now.end - was.end) > 0.001
  }

  var markupChanged: Bool { tools[.markup, default: .hidden] != .hidden && sentMarks != markupBase }

  /// A text that is being typed may be empty, which nobody could see.
  private var sentMarks: [MarkupMark] {
    markup.marks.filter { $0.kind != .text || $0.text?.contains { !$0.isWhitespace } ?? false }
  }

  /// Writing stands upright on the turned and straightened photo, so a turn draws it anew.
  private var redrawsMarkup: Bool {
    tools[.markup, default: .hidden] != .hidden && !sentMarks.isEmpty
      && (adjust.straighten != adjustBase.straighten || transform?.turn != transformBase?.turn)
  }

  public var hasChanges: Bool { transformChanged || adjustChanged || markupChanged || trimChanged }

  /// Whether Reset would change anything: the draft is not yet the untouched original.
  public var canReset: Bool {
    !(transform?.isNeutral ?? true) || !adjust.isNeutral || !markup.marks.isEmpty || !(trim?.isWhole ?? true)
  }

  public var canSave: Bool { hasChanges && !isSaving && !needsServer && !services.isReadOnly() }

  /// Whether this photo can be saved as another one: a still photo, on a server that makes copies, with every edit known
  /// here, as the copy is made of what is sent. A photo of this device always becomes another one.
  public var offersCopy: Bool {
    id != nil && asset?.kind == .image && services.support().copies && transformBase != nil && !hasUnknownEdits
      && tools[.adjust, default: .hidden] != .hidden && !hasUnknownMarks
  }

  /// As it is now, also when that is already saved; of the untouched original there is nothing to make.
  public var canSaveCopy: Bool {
    offersCopy && canReset && !isSaving && !needsServer && !services.isReadOnly()
      // The server keeps what this app does not know, so it cannot be told that a reset took that away.
      && !(wasReset && support.hasMore && !adjust.isNeutral)
  }

  /// The server is away, and this photo is edited there.
  public var needsServer: Bool { photo == nil && services.isOffline() }

  // MARK: Steps

  /// What is on screen, as a step keeps it.
  private var shown: EditDraft {
    EditDraft(
      transform: transform, adjust: adjust, look: look.map { AppliedLook($0, strength: lookStrength) }, marks: markup.marks, trim: trim,
      isReset: wasReset)
  }

  private func changed() {
    guard isRecording, !isHeld else { return }
    history.changed(to: shown)
    drawnStep = nil
  }

  /// Several values that change together are one step.
  private func change(_ body: () -> Void) {
    let was = isRecording
    isRecording = false
    body()
    isRecording = was
    changed()
  }

  /// A finger took a slider or a handle, or left it.
  public func hold(_ isHeld: Bool) {
    self.isHeld = isHeld
    if !isHeld { changed() }
  }

  /// Something may have been drawn. A slider of the drawing that moves further is still the same step.
  private func drew() {
    guard isRecording, !isHeld, markup.isSettled, markup.marks != history.present.marks else { return }
    if drawnStep == markup.stepNumber { history.went(on: shown) } else { history.changed(to: shown) }
    drawnStep = markup.stepNumber
  }

  public var canUndo: Bool { !isSaving && (history.canUndo || !markup.isSettled) }
  public var canRedo: Bool { !isSaving && history.canRedo }

  public func undo() {
    settle()
    go(to: history.position - 1)
  }

  public func redo() {
    settle()
    go(to: history.position + 1)
  }

  /// To one step of the history.
  public func jump(to step: Int) {
    settle()
    go(to: step)
  }

  /// What is still being typed or held is a step of its own.
  private func settle() {
    markup.finishText()
    if isHeld { hold(false) }
  }

  private func go(to step: Int) {
    guard !isSaving, phase == .ready, history.drafts.indices.contains(step) else { return }
    history.jump(to: step)
    let draft = history.present
    isRecording = false
    transform = draft.transform
    adjust = draft.adjust
    look = draft.look?.look
    lookStrength = draft.look?.strength ?? 100
    markup.show(draft.marks)
    trim = draft.trim
    wasReset = draft.isReset
    straightened = nil
    isDrawing = false
    showsDepth = false
    drawnStep = nil
    isRecording = true
    services.feel(.tick)
  }

  // MARK: Tones

  /// Only while the switches are on screen, so that no photo seems to have lost a colour.
  public var missingTones: Set<ToneChannel> { showsTones && tool == .adjust ? hiddenTones : [] }

  public func toggle(_ channel: ToneChannel) {
    if hiddenTones.remove(channel) == nil { hiddenTones.insert(channel) }
    services.feel(.tick)
  }

  /// Of the photo in these colours, without its crop.
  public func tones(_ adjust: ImageAdjust) async -> Tones? {
    guard let sample else { return nil }
    return await Task.detached { sample.tones(adjust) }.value
  }

  // MARK: Changes

  /// Back to the original: saved, it removes the edits, the adjustment and the trim.
  public func reset() {
    change {
      transform?.reset()
      adjust = .neutral
      markup.clear()
      look = nil
      straightened = nil
      isDrawing = false
      showsDepth = false
      wasReset = true
      trim?.reset()
    }
    services.feel(.toggle)
  }

  // MARK: Colours

  /// One slider moved by hand: the colours are no look any more.
  public func set(_ amount: ImageAdjust.Amount, _ value: Double) {
    guard adjust[amount] != value.rounded() else { return }
    change {
      adjust[amount] = value.rounded()
      look = nil
    }
  }

  /// A look takes the place of the other colours; nil is the photo's own. A negative stays inverted.
  public func choose(_ look: Look?, strength: Double = 100) {
    let strength = strength.rounded()
    change {
      self.look = look
      lookStrength = strength
      adjust = adjust.colours(of: look?.adjust(strength: strength, invert: adjust.invert) ?? ImageAdjust(invert: adjust.invert))
    }
  }

  /// The photo in its own colours, turned from a negative or not.
  public var isOriginal: Bool { adjust.colours(of: ImageAdjust(invert: adjust.invert)) == adjust }

  /// Values for the sliders worked out from the photo.
  public func applyAuto() {
    guard let sample else { return }
    look = nil
    adjust = adjust.colours(of: autoAdjust(rgba: sample.rgba, invert: adjust.invert))
    services.feel(.tick)
  }

  /// Small pictures of the photo with each look, nil as it was taken.
  public func lookPictures() async -> [Look?: CGImage] {
    guard let sample else { return [:] }
    let invert = adjust.invert
    return await Task.detached {
      var out: [Look?: CGImage] = [:]
      out[Look?.none] = sample.image(ImageAdjust(invert: invert))
      for look in Look.allCases { out[look] = sample.image(look.adjust(strength: 100, invert: invert)) }
      return out
    }.value
  }

  // MARK: Portrait

  /// Asks for the depth map, which the server makes the first time.
  public func loadDepth() async {
    guard let id, tools[.portrait, default: .hidden] != .hidden, depth == .none || depth == .failed else { return }
    depth = .loading
    let services = services, looksForFaces = facesFit
    async let picture = services.pictures.depth(id)
    // Without the faces the nearest thing is the subject.
    async let faces = looksForFaces ? (try? services.server.faces(id)) ?? [] : []
    let map = try? await picture, found = await faces
    guard let made = await Task.detached(operation: { map.flatMap { DepthMap($0) }.map { ($0, PortraitAim($0, faces: found)) } }).value else {
      depth = .failed
      return
    }
    (depth, aim) = (.ready(made.0), made.1)
  }

  public var depthMap: DepthMap? { if case let .ready(map) = depth { map } else { nil } }

  /// The portrait to change: the first change needs something to stay sharp.
  private func begun() -> Portrait {
    showsDepth = false
    guard !adjust.portrait.isActive, let aim else { return adjust.portrait }
    return adjust.portrait.aimed(aim)
  }

  /// What the Focus slider stands at, also before there is a portrait.
  public var focusShown: Double { adjust.portrait.isActive ? adjust.portrait.focus : aim?.focus ?? 0 }

  public func set(_ value: WritableKeyPath<Portrait, Double>, to number: Double) {
    var p = begun()
    p[keyPath: value] = number.rounded()
    adjust.portrait = p
  }

  public func choose(_ light: PortraitLight) {
    var p = begun()
    p.light = light
    p.lightStrength = light == .natural ? 0 : p.lightStrength == 0 ? 100 : p.lightStrength
    adjust.portrait = p
    services.feel(.tick)
  }

  /// What a first tap on the photo blurs with: enough to see, and short of the most.
  static let firstBlur = 50.0

  /// What was tapped, on the photo as it is seen, stays sharp and gets the light.
  public func tap(_ seen: UnitPoint2) {
    guard let depthMap, let picture else { return }
    let place = transform?.turn.undo(seen) ?? seen
    let taken = Straighten.undo(
      x: place.x, y: place.y, width: Double(picture.width), height: Double(picture.height), degrees: adjust.straighten)
    var p = begun()
    if !p.isActive { p.blur = Self.firstBlur }
    (p.lightX, p.lightY) = (taken.x, taken.y)
    p.focus = depthMap.near(p.lightX, p.lightY)
    adjust.portrait = p
    tapped = Tapped(place: seen, count: (tapped?.count ?? 0) + 1)
    services.feel(.tick)
  }

  /// What the pictures of the lights are lit on.
  public var lightAim: Portrait? {
    guard let aim else { return nil }
    return adjust.portrait.isActive ? adjust.portrait : Portrait.none.aimed(aim)
  }

  /// Small pictures of the photo in each light.
  public func lightPictures() async -> [PortraitLight: CGImage] {
    guard let sample, let depthMap, let lightAim else { return [:] }
    let work = Task.detached { sample.lights(depthMap, lightAim) }
    return await withTaskCancellationHandler { await work.value } onCancel: { work.cancel() }
  }

  // MARK: Lenses

  /// The one that is worn.
  public var lens: LensId? { markup.lenses.first?.lens }
  public var faces: [[Double]] { if case let .found(all) = lensFaces { all } else { [] } }

  /// Looks for the faces once. On a photo of this device nobody looks, and a lens is put on by hand.
  public func findFaces() async {
    guard lensFaces == .unknown || lensFaces == .failed else { return }
    guard let id else {
      lensFaces = .found([])
      return
    }
    lensFaces = .looking
    let found = try? await services.server.eyes(id)
    guard lensFaces == .looking else { return }
    lensFaces = found.map { .found($0) } ?? .failed
    if let waitingLens, tool == .lenses { put(waitingLens) }
    waitingLens = nil
  }

  /// One lens on every face; nil takes it off.
  public func wear(_ lens: LensId?) {
    waitingLens = nil
    if lens != nil, markup.lenses.isEmpty, lensFaces == .looking {
      waitingLens = lens
      return
    }
    put(lens)
    services.feel(.tick)
  }

  private func put(_ lens: LensId?) {
    let (canvas, region) = markupPlace
    markup.choose(lens: lens, faces: faces, text: lensText, in: region, canvas)
  }

  public func setLensText(_ text: String, isDone: Bool = true) {
    lensText = text
    markup.setLensText(text, isDone: isDone)
  }

  /// A face with each lens, nil as it is.
  public func lensPictures(_ eyes: [Double]?, side: Int) async -> [LensId?: CGImage] {
    let picture = picture, text = lensText
    let work = Task.detached {
      var out: [LensId?: CGImage] = [:]
      for lens in [nil] + LensId.allCases.map(Optional.some) where !Task.isCancelled {
        out[lens] = MarkupDrawing.sample(lens, on: picture, eyes: eyes, text: text, side: side)
      }
      return out
    }
    return await withTaskCancellationHandler { await work.value } onCancel: { work.cancel() }
  }

  // MARK: Markup

  /// The frame that is drawn in, at the size it has on screen.
  func markupCanvas(_ width: Double, _ height: Double) -> MarkupCanvas {
    MarkupDrawing.canvas(MarkupView(width: width, height: height, degrees: adjust.straighten, turn: transform?.turn ?? .none))
  }

  /// Without a photo's own size, as the picture is: only the shape counts.
  private var markupFrame: MarkupCanvas {
    markupCanvas(Double(picture?.width ?? 1), Double(picture?.height ?? 1))
  }

  /// What the crop keeps of the frame.
  private var markupPlace: (canvas: MarkupCanvas, region: MarkupBox) {
    let canvas = markupFrame, view = canvas.view, c = crop
    // The frame is mirrored, the crop is not.
    let left = view.mirrorsAcross ? 1 - c.x - c.width : c.x
    return (canvas, MarkupBox(x: left * view.width, y: c.y * view.height, width: c.width * view.width, height: c.height * view.height))
  }

  /// The drawing with its pictures, for the size the photo has; nil without one.
  private func markupUpload() async throws -> MarkupUpload? {
    let marks = sentMarks
    guard !marks.isEmpty, let size = asset?.size else { return nil }
    let view = MarkupView(
      width: Double(size.width), height: Double(size.height), degrees: adjust.straighten, turn: transform?.turn ?? .none)
    guard let made = await Task.detached(operation: { MarkupDrawing.upload(marks, view, longest: max(size.width, size.height)) }).value
    else { throw SaveError.failed("not drawn") }
    return made
  }

  // MARK: Straightening

  /// A mirrored photo turns the other way on screen than the original that is stored turned.
  private var sign: Double { transform?.turn.mirrored ?? false ? -1 : 1 }

  /// As the photo is seen: a higher number turns it clockwise.
  public var shownDegrees: Double {
    get { adjust.straighten * sign + 0 }
    set {
      straightened = nil
      adjust.straighten = (newValue * 10).rounded() / 10 * sign + 0
    }
  }

  public func straightenAutomatically() async {
    guard let sample = levelSample else { return }
    let found = await Task.detached { Straighten.find(rgba: sample.rgba, width: sample.width, height: sample.height) }.value
    guard let found else {
      straightened = .unclear
      return
    }
    // Less than this is not worth softening the photo for.
    let isStraight = abs(found) < 0.4
    straightened = isStraight ? .already : nil
    adjust.straighten = isStraight ? 0 : found
    services.feel(.tick)
  }

  /// The crop on the photo before it is turned and mirrored, which is where the vignette lies.
  public var crop: UnitRect { transform?.crop ?? transformBase?.crop ?? .whole }

  /// Leaving asks first when something is unsaved.
  public func close() {
    guard !isSaving else { return }
    if hasChanges { asksToDiscard = true } else { onClose() }
  }

  public func discard() {
    asksToDiscard = false
    onClose()
  }

  private enum Step {
    case markup(MarkupUpload?, [MarkupMark])
    /// Everything the server holds of the adjustment, before new values are sent.
    case clear
    case adjust(ImageAdjust), transform(TransformDraft), trim(TrimRange)
  }

  /// True when the server took all of it. Each part waits for the edited files of the one before, so two edit jobs never
  /// render one photo at once (as the web editor does); the last is waited for before the editor closes.
  @discardableResult
  public func save() async -> Bool {
    markup.finishText()
    guard hasChanges, !isSaving else { return false }
    if let photo { return await save(photo) }
    if services.isOffline() {
      services.toasts.say(strings(S.offline))
      return false
    }
    isSaving = true
    defer { isSaving = false }
    var steps: [Step] = []
    if markupChanged || redrawsMarkup {
      do {
        steps.append(.markup(try await markupUpload(), sentMarks))
      } catch {
        refused(error)
        return false
      }
    }
    if adjustChanged {
      if wasReset, support.hasMore, !adjust.isNeutral { steps.append(.clear) }
      steps.append(.adjust(adjust))
    }
    if transformChanged, let transform { steps.append(.transform(transform)) }
    if trimChanged, let trim { steps.append(.trim(trim)) }
    for step in steps {
      // Listening starts before asking: the event may come before the answer.
      let ready = services.readiness?.edited()
      do {
        try await send(step)
      } catch {
        refused(error)
        return false
      }
      switch step {
      case let .markup(_, marks): markupBase = marks
      case .clear:
        adjustBase = .neutral
        wasReset = false
      case let .adjust(value):
        adjustBase = value
        wasReset = false
      case let .transform(value): transformBase = value
      case let .trim(value): trimBase = value
      }
      await waitForFiles(ready)
    }
    services.feel(.confirm)
    services.toasts.say(strings(S.editor_edits_applied_success))
    onClose()
    return true
  }

  /// The photo as it is now becomes a new photo, and the one that is edited keeps the edits it had.
  @discardableResult
  public func saveCopy() async -> Bool {
    markup.finishText()
    guard canSaveCopy, let id, let transform else { return false }
    isSaving = true
    defer { isSaving = false }
    // Zeros are sent only to keep what this app does not know.
    let colours = adjust.isNeutral && (wasReset || !support.hasMore) ? nil : adjust
    let copy: EditCopy
    do {
      copy = try await services.server.saveCopy(id, transform.edits, colours, support, markupUpload())
    } catch {
      refused(error, S.editor_save_copy_error)
      return false
    }
    services.feel(.confirm)
    services.toasts.say(strings(copy.isStacked ? S.editor_save_copy_stacked : S.editor_save_copy_success))
    onClose()
    return true
  }

  /// Adds what was made of a photo of this device as another photo.
  private func save(_ photo: PhotoHere) async -> Bool {
    guard let device = services.device, let file, let transform, !services.isReadOnly() else { return false }
    isSaving = true
    defer { isSaving = false }
    let adjust = adjust, marks = sentMarks
    do {
      guard await device.mayAdd() else { throw SaveError.notAllowed }
      let made = await Task.detached { DeviceCopy.jpeg(file, adjust, transform, marks, taken: photo.taken) }.value
      guard let made else { throw SaveError.failed("not drawn") }
      try await device.add(made, name: photo.editedName)
    } catch {
      services.feel(.reject)
      services.toasts.say(strings(Self.words(error)))
      return false
    }
    services.feel(.confirm)
    services.toasts.say(strings(S.editor_device_saved))
    onClose()
    return true
  }

  private static func words(_ error: any Error) -> StringKey {
    switch error as? SaveError {
    case .notAllowed: S.download_not_allowed
    case .noSpace: S.download_no_space
    case .refused, .failed, nil: S.editor_edits_applied_error
    }
  }

  private func send(_ step: Step) async throws {
    guard let id else { return }
    let server = services.server
    switch step {
    case let .markup(markup, _):
      if let markup { try await server.setMarkup(id, markup) } else { try await server.removeMarkup(id) }
    case .clear: try await server.removeAdjust(id)
    case let .adjust(value):
      // Zeros are sent like any other value, so that what this app does not know stays; only a reset takes that away too.
      if value.isNeutral, wasReset || !support.looks {
        try await server.removeAdjust(id)
      } else {
        try await server.setAdjust(id, value, support)
      }
    case let .transform(value):
      let edits = value.edits
      if edits.isEmpty { try await server.removeEdits(id) } else { try await server.setEdits(id, edits) }
    case let .trim(value):
      if value.isWhole { try await server.removeTrim(id) } else { try await server.setTrim(id, start: value.start, end: value.end) }
    }
  }

  private func waitForFiles(_ events: AsyncStream<RemoteId>?) async {
    guard let events, let id else { return }
    let wait = services.readyWait
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await done in events where done == id { return } }
      group.addTask { try? await Task.sleep(for: wait) }
      await group.next()
      group.cancelAll()
    }
  }

  /// The photo stays as the server has it; what was asked stays here to be tried again.
  private func refused(_ error: any Error, _ words: StringKey = S.editor_edits_applied_error) {
    services.feel(.reject)
    if case AppError.offline = error {
      services.toasts.say(strings(S.offline))
    } else {
      services.toasts.say(strings(words))
    }
  }
}
