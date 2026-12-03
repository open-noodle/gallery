#if canImport(UIKit)
import CoreModel
import GalleryStrings
import UIKit
import UIMotion

/// One photo for VoiceOver, at any density. It belongs to a key and is kept while that is on screen, so the focus stays on
/// its photo when the list around it changes.
final class PhotoElement: UIAccessibilityElement {
  let key: RowKey
  private weak var view: GridView?

  init(_ key: RowKey, _ view: GridView) {
    self.key = key
    self.view = view
    super.init(accessibilityContainer: view)
  }

  override var accessibilityFrame: CGRect {
    get {
      guard let view, let i = view.index.find(key), let r = view.rect(at: i) else { return .zero }
      return UIAccessibility.convertToScreenCoordinates(r, in: view)
    }
    set {}
  }

  override var accessibilityLabel: String? {
    get {
      guard let view, let i = view.index.find(key) else { return nil }
      let f = view.index.tile(i), d = view.details?.detail(key), s = view.strings
      let kind =
        f.contains(.video) ? s(S.video) : f.contains(.motion) ? "Live Photo" : f.contains(.gif) ? "GIF" : s(S.cleanup_photo)
      return [kind, view.words.long(view.index.day(i)), d?.place].compactMap { $0 }.joined(separator: ", ")
    }
    set {}
  }

  /// What its marks say: they are pictures.
  override var accessibilityValue: String? {
    get {
      guard let view, let i = view.index.find(key) else { return nil }
      let f = view.index.tile(i), d = view.details?.detail(key), s = view.strings
      var out: [String] = []
      if f.contains(.video), let n = d?.seconds { out.append(Tile.time(n)) }
      if f.contains(.stack) { out.append(s(S.stack)) }
      if f.contains(.favorite) { out.append(s(S.favorite)) }
      if case .running = d?.upload {
        out.append(s(S.uploading))
      } else if d?.upload == .failed {
        out.append(s(S.timeline_tile_upload_failed))
      } else if f.contains(.onDevice) && !f.contains(.onServer) {
        out.append(s(S.timeline_tile_not_backed_up))
      }
      if f.spaces > 0 { out.append(s(S.timeline_tile_in_spaces, ["count": .number(f.spaces)])) }
      return out.isEmpty ? nil : out.joined(separator: ", ")
    }
    set {}
  }

  override var accessibilityTraits: UIAccessibilityTraits {
    get {
      guard let view else { return [.image, .button] }
      if view.locked.contains(key) { return [.image, .button, .selected, .notEnabled] }
      return view.chosen.contains(key) ? [.image, .button, .selected] : [.image, .button]
    }
    set {}
  }

  override var accessibilityCustomActions: [UIAccessibilityCustomAction]? {
    get {
      guard let view else { return nil }
      var out: [UIAccessibilityCustomAction] = []
      if view.selectable {
        // A selected one is taken out by activating it.
        let on = view.chosen.contains(key)
        out.append(
          UIAccessibilityCustomAction(name: view.strings(on ? S.deselect_all : S.select)) { [weak view, key] _ in
            guard let view else { return false }
            if on { view.clearSelection() } else { view.select(key) }
            Haptics.shared.play(.toggle)
            return true
          })
      }
      return out + view.photoActions(key)
    }
    set {}
  }

  override func accessibilityActivate() -> Bool {
    guard let view, let i = view.index.find(key) else { return false }
    view.activate(i)
    return true
  }

  override func accessibilityElementDidBecomeFocused() {
    view?.focusedKey = key
    view?.reveal(key)
  }

  override func accessibilityElementDidLoseFocus() { if view?.focusedKey == key { view?.focusedKey = nil } }
}

/// A day heading, a year heading, or a month or year chip. Doing it selects its photos.
final class HeadingElement: UIAccessibilityElement {
  /// Position of its first photo in the snapshot shown.
  var first = 0
  var span = 0..<0
  var frameNow: () -> CGRect = { .zero }
  private weak var view: GridView?

  init(_ view: GridView) {
    self.view = view
    super.init(accessibilityContainer: view)
  }

  override var accessibilityFrame: CGRect {
    get { view.map { UIAccessibility.convertToScreenCoordinates(frameNow(), in: $0) } ?? .zero }
    set {}
  }

  override var accessibilityTraits: UIAccessibilityTraits {
    get { .header }
    set {}
  }

  override var accessibilityValue: String? {
    get { view.map { $0.strings(S.memory_assets_count, ["count": .number(span.count)]) } }
    set {}
  }

  override var accessibilityCustomActions: [UIAccessibilityCustomAction]? {
    get {
      guard let view, view.selectable else { return nil }
      return [
        UIAccessibilityCustomAction(name: view.strings(S.select)) { [weak self, weak view] _ in
          guard let self, let view else { return false }
          view.selectSpan(span)
          return true
        }
      ]
    }
    set {}
  }

  override func accessibilityActivate() -> Bool {
    guard let view, !view.chosen.isEmpty else { return false }
    view.selectSpan(span)
    return true
  }
}

extension GridView {
  func element(_ k: RowKey) -> PhotoElement {
    if let e = elements[k] { return e }
    let e = PhotoElement(k, self)
    elements[k] = e
    return e
  }

  /// What is on screen, in reading order: a heading or chip before its photos, the scrubber last.
  public override var accessibilityElements: [Any]? {
    get {
      guard index.size > 0, bounds.width > 0, !zooming else { return [scrubber] }
      let g = grid
      let a = max(0, g.at(0, max(0, offset))), b = max(a, g.at(bounds.width - 1, max(0, offset + bounds.height)))
      var out: [Any] = []
      if let banner, banner.frame.maxY > scroll.contentOffset.y { out.append(banner) }
      var kept: [RowKey: PhotoElement] = [:], heads: [Int: HeadingElement] = [:]
      func add(_ first: Int, _ span: Range<Int>, _ title: String, _ frame: @escaping () -> CGRect) {
        let e = headingElements[first] ?? HeadingElement(self)
        e.first = first
        e.span = span
        e.accessibilityLabel = title
        e.frameNow = frame
        heads[first] = e
        out.append(e)
      }
      let chips = density.chips(settled)
      for i in a...b {
        if g.flow {
          if chips, let k = g.marks.firstIndex(of: i, sorted: true), levels[settled]?.frame(label: k, offset) != nil {
            let c = words.month(index.month(i))
            add(i, g.span(k), g.group == .year ? "\(index.month(i) / 12)" : c) { [weak self] in
              guard let self else { return .zero }
              return levels[settled]?.frame(label: k, offset) ?? .zero
            }
          }
        } else if let s = g.starts.firstIndex(of: i, sorted: true), !(g.gaps && s == 0) {
          add(i, i..<g.end(s), g.group == .day ? words.long(index.day(i)) : "\(index.month(i) / 12)") { [weak self] in
            guard let self, s < grid.tops.count else { return .zero }
            return CGRect(x: 0, y: grid.tops[s] - offset, width: grid.width, height: grid.header)
          }
        }
        guard let r = rect(at: i), r.maxY > head * 0.5 else { continue }
        let k = index.key(i)
        if veiled(k) { continue }
        let e = element(k)
        kept[k] = e
        out.append(e)
      }
      if let f = focusedKey, let e = elements[f] { kept[f] = e }
      elements = kept
      headingElements = heads
      out.append(scrubber)
      return out
    }
    set {}
  }

  /// The list, or what is on screen, changed: the focus stays on its photo, or goes to the one that took its place.
  func accessChanged() {
    guard UIAccessibility.isVoiceOverRunning || UIAccessibility.isSwitchControlRunning, !accessQueued else { return }
    accessQueued = true
    DispatchQueue.main.async { [weak self] in
      guard let self else { return }
      accessQueued = false
      UIAccessibility.post(notification: .layoutChanged, argument: focusTarget)
    }
  }

  /// Nil leaves the focus where it is.
  var focusTarget: PhotoElement? {
    guard let f = focusedKey, index.find(f) == nil, index.size > 0 else { return nil }
    return element(index.key(topPosition))
  }

  public override func accessibilityScroll(_ d: UIAccessibilityScrollDirection) -> Bool {
    let page = max(100, bounds.height - head - 120)
    switch d {
    case .down, .next: setOffset(offset + page)
    case .up, .previous: setOffset(offset - page)
    default: return false
    }
    onScroll(offset)
    wake()
    let t =
      timeRange.map { [$0.main, $0.under].filter { !$0.isEmpty }.joined(separator: ", ") }
      ?? [mark.main, mark.sub].joined(separator: " ")
    UIAccessibility.post(notification: .pageScrolled, argument: t)
    return true
  }

  public override func accessibilityPerformEscape() -> Bool {
    if chosen.isEmpty { return false }
    clearSelection()
    return true
  }

  /// From one day or month to the next, whatever the density.
  func rotors() {
    func rotor(_ name: StringKey, _ starts: @escaping (TimelineIndex) -> [Int]) -> UIAccessibilityCustomRotor {
      UIAccessibilityCustomRotor(name: strings(name)) { [weak self] p in
        guard let self, index.size > 0 else { return nil }
        let at = (p.currentItem.targetElement as? PhotoElement).flatMap { self.index.find($0.key) } ?? topPosition
        let list = starts(index), now = floorIndex(list, at)
        let to = p.searchDirection == .next ? now + 1 : list[now] == at ? now - 1 : now
        guard list.indices.contains(to) else { return nil }
        jump(list[to])
        return UIAccessibilityCustomRotorItemResult(targetElement: element(index.key(list[to])), targetRange: nil)
      }
    }
    accessibilityCustomRotors = [rotor(S.days) { $0.dayStarts }, rotor(S.timeline_grouping_months) { $0.monthStarts }]
  }
}

extension [Int] {
  /// Where a value is in a sorted list.
  func firstIndex(of v: Int, sorted: Bool) -> Int? {
    let k = floorIndex(self, v)
    return indices.contains(k) && self[k] == v ? k : nil
  }
}
#endif
