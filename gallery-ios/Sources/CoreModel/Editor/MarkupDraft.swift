import Foundation

public enum MarkupTool: String, CaseIterable, Hashable, Sendable {
  case pen, highlighter, pencil, eraser, select

  /// What it draws; nil for the eraser and Select.
  public var kind: MarkupKind? { MarkupKind(rawValue: rawValue) }
}

/// A signature kept on this device: its lines as parts of its box, and how wide the box is for its height.
public struct Signature: Codable, Hashable, Sendable {
  public var strokes: [[Double]]
  public var ratio: Double

  public init(strokes: [[Double]], ratio: Double) {
    self.strokes = strokes
    self.ratio = ratio
  }

  /// Of what a finger drew; nil when that is nothing.
  public init?(drawn: [[MarkupPoint]]) {
    guard drawn.contains(where: { $0.count > 1 }) else { return nil }
    let places = drawn.flatMap(\.self), xs = places.map(\.x), ys = places.map(\.y)
    let left = xs.min()!, top = ys.min()!, width = max(xs.max()! - left, 1), height = max(ys.max()! - top, 1)
    func part(_ value: Double) -> Double { webRound(value * 10_000) / 10_000 }
    // No more than the server takes.
    let kept = drawn.filter { !$0.isEmpty }.prefix(200).map { line in
      line.reduce(into: [Double]()) { $0 = MarkupMark.extended($0, by: MarkupPoint(part(($1.x - left) / width), part(($1.y - top) / height))) }
    }
    // A flat line is no shape to pull at.
    self.init(strokes: Array(kept), ratio: min(max(width / height, 0.25), 12))
  }
}

/// What is drawn on a photo and the tool it is drawn with (`markup-tools.svelte.ts` of the web). Places are in the frame.
public struct MarkupDraft: Equatable, Sendable {
  /// What Add puts in the middle of the photo.
  public static let added: [MarkupKind] = [.text, .arrow, .line, .box, .oval, .star, .bubble, .magnifier, .signature]
  /// The most the server takes.
  static let mostMarks = 1000
  /// The ruler turns a line in steps of this many degrees.
  private static let rulerStep = 15.0
  /// The server takes this many lenses.
  static let mostLenses = 20

  /// The lowest first.
  public private(set) var marks: [MarkupMark]
  public private(set) var tool = MarkupTool.pen
  public private(set) var isRuler = false
  public private(set) var color = MarkupColor.red.hex
  private var widths: [MarkupTool: Double] = [.pen: 6, .highlighter: 28, .pencil: 4]
  private var opacities: [MarkupTool: Double] = [.pen: 100, .highlighter: 45, .pencil: 90]
  /// Which mark is changed with Select.
  public private(set) var selection: Int?
  public private(set) var isSigning = false
  /// The stickers to choose from are open.
  public var isPickingSticker = false

  /// The Lenses tab is open: fingers only move lenses.
  public private(set) var isLenses = false
  /// The tool that comes back when it closes.
  private var toolBefore = MarkupTool.pen

  /// Every state the drawing had, to go back to. The first is what was opened.
  private var steps: [[MarkupMark]]
  private var step = 0
  /// A slider that is moved further is one step.
  private var group: String?
  /// Another number for every step: the same one while a step goes on.
  public private(set) var stepNumber = 0

  private struct Stroke: Equatable {
    var start: MarkupPoint
    var last: MarkupPoint
    var path: [MarkupPoint]
    var isNeat = false
  }
  private struct Move: Equatable {
    var start: MarkupPoint
    var points: [Double]
    var width: Double
    var handle: Int?
  }
  private var stroke: Stroke?
  private var move: Move?
  /// The drawing when the finger went down.
  private var before: [MarkupMark]?

  public init(_ marks: [MarkupMark] = []) {
    self.marks = marks
    steps = [marks]
  }

  public var selected: MarkupMark? {
    guard tool == .select, let selection, marks.indices.contains(selection) else { return nil }
    return marks[selection]
  }

  public var isDrawing: Bool { stroke != nil }

  // MARK: Tools

  public mutating func choose(_ tool: MarkupTool) {
    finishText()
    self.tool = tool
    selection = nil
    isSigning = false
    if tool.kind == nil { isRuler = false }
  }

  public mutating func toggleRuler() {
    if tool.kind == nil { choose(.pen) }
    isRuler.toggle()
  }

  /// Of what is selected, or of the tool.
  public var shownColor: String { selected?.color ?? color }
  public var shownWidth: Double { selected?.width ?? widths[tool] ?? 0 }
  public var shownOpacity: Double { selected?.opacity ?? opacities[tool] ?? 0 }

  public mutating func setColor(_ color: String, isDone: Bool = true) {
    self.color = color
    change("color", isDone) { $0.color = color }
  }

  public mutating func setWidth(_ width: Double, isDone: Bool = true) {
    if tool.kind == nil { change("width", isDone) { $0.width = width } } else { widths[tool] = width }
  }

  public mutating func setOpacity(_ opacity: Double, isDone: Bool = true) {
    if tool.kind == nil { change("opacity", isDone) { $0.opacity = opacity } } else { opacities[tool] = opacity }
  }

  public mutating func setFont(_ font: MarkupFont) { change("font", true) { $0.font = font } }
  public mutating func setFilled(_ filled: Bool) { change("filled", true) { $0.filled = filled } }
  /// A step only once the typing ends.
  public mutating func setText(_ text: String) { change("text", false) { $0.text = String(text.prefix(500)) } }

  /// Ends typing. A text without a word would be a mark nobody can see.
  public mutating func finishText() {
    if isLenses { return commit("lens:text") }
    guard let selected, let selection, selected.kind == .text else { return }
    if selected.text?.contains(where: { !$0.isWhitespace }) ?? false { commit("\(selection):text") } else { removeSelected() }
  }

  private mutating func change(_ name: String, _ isDone: Bool, _ body: (inout MarkupMark) -> Void) {
    guard selected != nil, let selection else { return }
    body(&marks[selection])
    if isDone { commit("\(selection):\(name)") }
  }

  public mutating func removeSelected() {
    guard selected != nil, let selection else { return }
    marks.remove(at: selection)
    self.selection = nil
    commit()
  }

  /// Another signature takes the place of the selected one.
  public mutating func signAgain() {
    removeSelected()
    choose(.select)
    isSigning = true
  }

  public mutating func stopSigning() { isSigning = false }

  // MARK: Lenses

  /// Changes between drawing and moving lenses.
  public mutating func showLenses(_ isLenses: Bool) {
    guard isLenses != self.isLenses else { return }
    if isLenses { toolBefore = tool.kind == nil ? .pen : tool }
    choose(isLenses ? .select : toolBefore)
    self.isLenses = isLenses
  }

  public var lenses: [MarkupMark] { marks.filter { $0.kind == .lens } }

  /// One lens, on every face of the photo; nil takes it away. Another one goes where the last one was, also when its eyes were
  /// moved. Without a face it goes in the middle of `region`, for people to pull onto the eyes.
  public mutating func choose(lens: LensId?, faces: [[Double]], text: String, in region: MarkupBox, _ canvas: MarkupCanvas) {
    cancel()
    let now = lenses, others = marks.filter { $0.kind != .lens }, opacity = now.first?.opacity ?? 100
    let eyes = !now.isEmpty ? now.map(\.points) : faces.isEmpty ? [Self.middle(region, canvas.view)] : faces
    let room = max(min(Self.mostLenses, Self.mostMarks - others.count), 0)
    let added = lens.map { id in
      eyes.prefix(room).map { eyes in
        MarkupMark(.lens, points: eyes, color: MarkupColor.white.hex, width: 1, opacity: opacity, text: id.lens.hasText ? text : nil, lens: id)
      }
    } ?? []
    marks = others + added
    // On a face it needs no pulling, and the dots would hide what it looks like.
    selection = !added.isEmpty && faces.isEmpty ? others.count : nil
    commit()
  }

  private static func middle(_ region: MarkupBox, _ view: MarkupView) -> [Double] {
    let reach = min(region.width, region.height) * 0.08, angle = -Double(view.rotation) * .pi / 180
    // What is mirrored on screen has its left eye on the right.
    let side = view.mirrorsAcross == view.mirrorsDown ? 1.0 : -1
    let dx = cos(angle) * reach * side, dy = sin(angle) * reach * side, x = region.x + region.width / 2, y = region.y + region.height / 2
    return ends(MarkupPoint(x - dx, y - dy), MarkupPoint(x + dx, y + dy), view)
  }

  public mutating func setLensStrength(_ opacity: Double, isDone: Bool = true) { changeLenses("opacity", isDone) { $0.opacity = opacity } }
  public mutating func setLensText(_ text: String, isDone: Bool = true) { changeLenses("text", isDone) { $0.text = String(text.prefix(40)) } }

  private mutating func changeLenses(_ name: String, _ isDone: Bool, _ body: (inout MarkupMark) -> Void) {
    for i in marks.indices where marks[i].kind == .lens { body(&marks[i]) }
    if isDone { commit("lens:\(name)") }
  }

  // MARK: Steps

  public var canUndo: Bool { step > 0 && !isBusy }
  public var canRedo: Bool { step < steps.count - 1 && !isBusy }
  private var isBusy: Bool { stroke != nil || move != nil }
  /// Nothing is under a finger or being typed: what is drawn is a step.
  public var isSettled: Bool { before == nil && marks == steps[step] }

  /// Another drawing takes the place of this one, with the same tools. It has no way back of its own.
  public mutating func show(_ marks: [MarkupMark]) {
    (before, stroke, move, group) = (nil, nil, nil, nil)
    if marks != self.marks { selection = nil }
    self.marks = marks
    (steps, step) = ([marks], 0)
    stepNumber += 1
  }

  public mutating func undo() { go(step - 1) }
  public mutating func redo() { go(step + 1) }

  private mutating func go(_ to: Int) {
    guard steps.indices.contains(to), !isBusy else { return }
    step = to
    marks = steps[to]
    selection = nil
    group = nil
    stepNumber += 1
  }

  private mutating func commit(_ group: String? = nil) {
    guard marks != steps[step] else { return }
    if let group, group == self.group, step > 0 {
      steps[step] = marks
      steps.removeSubrange((step + 1)...)
    } else {
      steps.removeSubrange((step + 1)...)
      steps.append(marks)
      step += 1
      stepNumber += 1
    }
    self.group = group
  }

  /// Everything is taken away, which can be undone.
  public mutating func clear() {
    cancel()
    marks = []
    selection = nil
    isSigning = false
    commit()
  }

  // MARK: Adding

  /// A sticker is larger than words are.
  public mutating func add(sticker: String, in region: MarkupBox, _ canvas: MarkupCanvas) {
    isPickingSticker = false
    add(.text, text: sticker, of: 0.28, in: region, canvas)
  }

  /// One that was uploaded, by its id.
  public mutating func add(picture: String, in region: MarkupBox, _ canvas: MarkupCanvas) {
    isPickingSticker = false
    add(.picture, of: 0.28, picture: picture, in: region, canvas)
  }

  /// Puts something in the middle of `region`, which is what the crop keeps of the frame. A signature needs one that was made. Letters
  /// are `part` of its shorter side.
  public mutating func add(
    _ kind: MarkupKind, text: String = "", of part: Double = 0.12, signature: Signature? = nil, picture: String? = nil, in region: MarkupBox, _ canvas: MarkupCanvas
  ) {
    if kind == .signature, signature == nil {
      choose(.select)
      isSigning = true
      return
    }
    guard marks.count < Self.mostMarks else { return }
    let view = canvas.view, size = min(region.width, region.height)
    let x = region.x + region.width / 2, y = region.y + region.height / 2
    func place(_ dx: Double, _ dy: Double) -> [Double] {
      let p = view.toPhoto(MarkupPoint(x + dx, y + dy))
      return [p.x, p.y]
    }
    func box(_ width: Double, _ height: Double) -> [Double] {
      let across = view.isSideways ? height : width, down = view.isSideways ? width : height
      return view.corners(MarkupBox(x: x - across / 2, y: y - down / 2, width: across, height: down))
    }
    var mark = MarkupMark(kind, points: [], color: color)
    switch kind {
    case .text:
      mark.width = min(max(webRound(size * part / view.unit), 1), 1000)
      mark.text = text
      mark.font = .plain
      mark.points = place(0, 0)
    case .picture:
      mark.width = min(max(webRound(size * part / view.unit), 1), 1000)
      mark.picture = picture
      mark.points = place(0, 0)
    // They are chosen on their own tab.
    case .lens: return
    case .magnifier:
      mark.color = MarkupColor.white.hex
      mark.points = place(0, 0) + place(size * 0.2, 0)
    case .signature:
      guard let signature else { return }
      let width = min(size * 0.6, size * 0.4 * signature.ratio)
      mark.width = 6
      mark.strokes = signature.strokes
      mark.points = box(width, width / signature.ratio)
    case .bubble: mark.points = box(size * 0.5, size * 0.36)
    case .box, .oval, .star: mark.points = box(size * 0.4, size * 0.4)
    case .arrow, .line, .pen, .highlighter, .pencil:
      // Up to the right on screen, however the photo is turned.
      let angle = Double(-45 - view.rotation) * .pi / 180, dx = cos(angle) * size * 0.2, dy = sin(angle) * size * 0.2
      mark.points = place(-dx, -dy) + place(dx, dy)
    }
    choose(.select)
    marks.append(mark)
    selection = marks.count - 1
    commit()
  }

  // MARK: Fingers

  public struct Handle: Hashable, Sendable {
    public let index: Int
    public let place: MarkupPoint
  }

  /// Where the selected mark can be pulled into another shape.
  public func handles(_ canvas: MarkupCanvas) -> [Handle] {
    guard let mark = selected, !mark.kind.isFreehand else { return [] }
    if mark.kind.isSized {
      let b = canvas.box(mark)
      return [Handle(index: 1, place: MarkupPoint(b.x + b.width, b.y + b.height))]
    }
    let places = MarkupMark.places(mark.points)
    guard places.count == 2 else { return [] }
    switch mark.kind {
    case .arrow, .line, .lens: return places.enumerated().map { Handle(index: $0.offset, place: canvas.view.toFrame($0.element)) }
    case .magnifier: return [Handle(index: 1, place: canvas.view.toFrame(places[1]))]
    default:
      let b = canvas.box(mark)
      return [Handle(index: 0, place: MarkupPoint(b.x, b.y)), Handle(index: 1, place: MarkupPoint(b.x + b.width, b.y + b.height))]
    }
  }

  /// `reach` is how near a handle has to be touched, `slack` how near a drawing.
  public mutating func press(_ p: MarkupPoint, slack: Double, reach: Double, _ canvas: MarkupCanvas) {
    cancel()
    finishText()
    before = marks
    switch tool {
    case .eraser: erase(p, slack, canvas)
    case .select:
      let handle = handles(canvas).first { $0.place.distance(to: p) < reach }?.index
      if handle == nil { selection = canvas.index(of: marks, at: p, slack: slack, isLenses: isLenses) }
      if let selected { move = Move(start: p, points: selected.points, width: selected.width, handle: handle) }
    case .pen, .highlighter, .pencil:
      guard marks.count < Self.mostMarks, let kind = tool.kind else { return }
      let place = canvas.view.toPhoto(p)
      marks.append(MarkupMark(
        kind, points: [place.x, place.y], color: color, width: widths[tool] ?? 6, opacity: opacities[tool] ?? 100))
      stroke = Stroke(start: p, last: p, path: [p])
    }
  }

  /// True when a line grew, which `neaten` turns into a shape once the finger rests.
  @discardableResult
  public mutating func drag(_ p: MarkupPoint, slack: Double, _ canvas: MarkupCanvas) -> Bool {
    if before != nil, tool == .eraser {
      erase(p, slack, canvas)
    } else if let move {
      moved(move, p, canvas)
    } else if let stroke, !stroke.isNeat {
      return draw(stroke, p, canvas)
    }
    return false
  }

  public mutating func release() {
    guard before != nil else { return }
    (before, stroke, move) = (nil, nil, nil)
    commit()
  }

  /// What is being drawn or moved goes back: a second finger came down.
  public mutating func cancel() {
    if let before { marks = before }
    (before, stroke, move) = (nil, nil, nil)
  }

  /// Moves the selected mark by so much, as the screen shows it.
  public mutating func nudge(right: Double, down: Double, _ canvas: MarkupCanvas) {
    guard let selected else { return }
    let angle = -Double(canvas.view.rotation) * .pi / 180
    let dx = cos(angle) * right - sin(angle) * down, dy = sin(angle) * right + cos(angle) * down
    change("points", true) { $0.points = Self.shifted(selected.points, dx, dy, canvas.view) }
  }

  /// A line becomes the shape it looks like. True when it did.
  @discardableResult
  public mutating func neaten(_ canvas: MarkupCanvas) -> Bool {
    guard let stroke, !stroke.isNeat, !isRuler, let shape = NeatShape(stroke.path), let kind = tool.kind else { return false }
    // A highlighter only gets straight: a box or an arrow would not be drawn with one.
    if kind == .highlighter, shape.kind != .line { return false }
    self.stroke?.isNeat = true
    let from = shape.from, to = shape.to, last = marks.count - 1
    // A straight line of a pen, highlighter or pencil still looks like one.
    marks[last].kind = shape.kind == .line ? kind : shape.kind
    marks[last].points = shape.kind.isLine
      ? Self.ends(from, to, canvas.view)
      : canvas.view.corners(MarkupBox(x: from.x, y: from.y, width: to.x - from.x, height: to.y - from.y))
    return true
  }

  private static func ends(_ from: MarkupPoint, _ to: MarkupPoint, _ view: MarkupView) -> [Double] {
    let a = view.toPhoto(from), b = view.toPhoto(to)
    return [a.x, a.y, b.x, b.y]
  }

  private static func shifted(_ points: [Double], _ dx: Double, _ dy: Double, _ view: MarkupView) -> [Double] {
    let from = view.toPhoto(MarkupPoint(0, 0)), to = view.toPhoto(MarkupPoint(dx, dy))
    // The server takes nothing further out.
    return points.enumerated().map { min(max($0.element + ($0.offset % 2 == 0 ? to.x - from.x : to.y - from.y), -4), 5) }
  }

  private mutating func erase(_ p: MarkupPoint, _ slack: Double, _ canvas: MarkupCanvas) {
    if let index = canvas.index(of: marks, at: p, slack: slack) { marks.remove(at: index) }
  }

  private mutating func moved(_ move: Move, _ p: MarkupPoint, _ canvas: MarkupCanvas) {
    guard var mark = selected else { return }
    let view = canvas.view
    mark.points = move.points
    if mark.kind.isSized, move.handle != nil {
      // It grows around its middle, as far as its corner is pulled.
      mark.width = move.width
      let b = canvas.box(mark), long = hypot(b.width, b.height)
      let size = move.width * hypot(p.x - b.x - b.width / 2, p.y - b.y - b.height / 2) * 2 / (long == 0 ? 1 : long), sizes = MarkupMark.textSizes
      change("width", false) { $0.width = min(max(webRound(size), sizes.lowerBound), sizes.upperBound) }
      return
    }
    let points: [Double]
    if let handle = move.handle {
      if [.arrow, .line, .magnifier, .lens].contains(mark.kind) {
        let place = view.toPhoto(p)
        var all = move.points
        (all[handle * 2], all[handle * 2 + 1]) = (place.x, place.y)
        points = all
      } else {
        let b = canvas.box(mark)
        // The other corner stays where it is.
        let fixedX = handle == 0 ? b.x + b.width : b.x, fixedY = handle == 0 ? b.y + b.height : b.y
        let x = handle == 0 ? min(p.x, fixedX - 4) : max(p.x, fixedX + 4), y = handle == 0 ? min(p.y, fixedY - 4) : max(p.y, fixedY + 4)
        points = view.corners(MarkupBox(x: min(x, fixedX), y: min(y, fixedY), width: abs(x - fixedX), height: abs(y - fixedY)))
      }
    } else {
      points = Self.shifted(move.points, p.x - move.start.x, p.y - move.start.y, view)
    }
    change("points", false) { $0.points = points }
  }

  private mutating func draw(_ stroke: Stroke, _ p: MarkupPoint, _ canvas: MarkupCanvas) -> Bool {
    let last = marks.count - 1, start = stroke.start, view = canvas.view
    if isRuler {
      let step = Self.rulerStep * .pi / 180, angle = webRound(atan2(p.y - start.y, p.x - start.x) / step) * step, length = start.distance(to: p)
      marks[last].points = Self.ends(start, MarkupPoint(start.x + cos(angle) * length, start.y + sin(angle) * length), view)
      return false
    }
    if p.distance(to: stroke.last) <= 2 { return false }
    self.stroke?.last = p
    self.stroke?.path.append(p)
    marks[last].points = MarkupMark.extended(marks[last].points, by: view.toPhoto(p))
    return true
  }
}
