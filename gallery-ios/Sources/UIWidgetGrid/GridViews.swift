#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion

// A page of widgets in edit mode and out of it (moved from the Filters page, #1425): the grid, each widget's jiggle, hold,
// menu, − and handle, the lifted copy, the size label, Hidden and Reset. The page draws each widget's contents and adds
// items of its own to the menu; everything else is here.

/// The page's grid: each widget at its packed cell, `cell` points high with `gap` between, the columns sharing the width. A
/// band takes the whole width of its row, as tall as it measures itself. `bandGap`, where a page gives one, stands above each
/// band row instead of `gap`: the Collections page's bands are today's shelves, which carry their own spacing. Such a page may
/// also give a `lead` above a row of cells that starts the grid or follows a band, and an `inset` that cells stand in from
/// each side (`GridSpacing`).
public struct WidgetGrid<ID: GridID>: Layout {
  let columns: Int
  let cell: CGFloat
  let gap: CGFloat
  let bandGap: CGFloat?
  let lead: CGFloat
  let inset: CGFloat
  let packed: [PackedGridItem<ID>]
  /// Band heights measured elsewhere, for a layer of the grid whose views do not measure themselves (the − and handles).
  let bandHeights: [ID: CGFloat]

  public init(
    columns: Int, cell: CGFloat, gap: CGFloat, bandGap: CGFloat? = nil, lead: CGFloat = 0, inset: CGFloat = 0,
    packed: [PackedGridItem<ID>], bandHeights: [ID: CGFloat] = [:]
  ) {
    self.bandHeights = bandHeights
    self.columns = columns
    self.cell = cell
    self.gap = gap
    self.bandGap = bandGap
    self.lead = lead
    self.inset = inset
    self.packed = packed
  }

  /// With a `bandGap`, the page spaces its rows as `GridSpacing` says.
  private var spacing: GridSpacing? {
    bandGap.map { GridSpacing(cell: cell, gap: gap, bandGap: $0, lead: lead, inset: inset) }
  }

  /// With a `bandGap`: each row's top and height, summed row by row (as a stack places its children). Nil otherwise, where
  /// the rows are placed as before.
  private func spaced(_ subviews: Subviews, width: CGFloat) -> (tops: [CGFloat], heights: [CGFloat])? {
    guard let spacing else { return nil }
    let rows = packed.map { $0.row + $0.rows }.max() ?? 0
    var heights = Array(repeating: Double(cell), count: rows), isBand = Array(repeating: false, count: rows)
    for (view, p) in zip(subviews, packed) where p.isBand {
      heights[p.row] = bandHeights[p.id] ?? view.sizeThatFits(ProposedViewSize(width: width, height: nil)).height
      isBand[p.row] = true
    }
    let tops = spacing.tops(heights: heights, isBand: isBand)
    return (tops.map { CGFloat($0) }, heights.map { CGFloat($0) })
  }

  /// The bottom of the last row, from `spaced`.
  private func bottom(_ rows: (tops: [CGFloat], heights: [CGFloat])) -> CGFloat {
    guard let top = rows.tops.last, let height = rows.heights.last else { return 0 }
    return top + height
  }

  /// What each row's height adds to `cell`, from the first row; nil without bands.
  private func taller(_ subviews: Subviews, width: CGFloat) -> [CGFloat]? {
    guard packed.contains(where: \.isBand) else { return nil }
    let rows = packed.map { $0.row + $0.rows }.max() ?? 0
    var extra = Array(repeating: CGFloat(0), count: rows)
    for (view, p) in zip(subviews, packed) where p.isBand {
      extra[p.row] = view.sizeThatFits(ProposedViewSize(width: width, height: nil)).height - cell
    }
    return extra
  }

  /// What the rows above `row` add.
  private func above(_ row: Int, _ extra: [CGFloat]?) -> CGFloat {
    guard let extra else { return 0 }
    return extra.prefix(row).reduce(0, +)
  }

  public func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let rows = packed.map { $0.row + $0.rows }.max() ?? 0
    let width = proposal.width ?? 360
    if let rows = spaced(subviews, width: width) { return CGSize(width: width, height: bottom(rows)) }
    let extra = taller(subviews, width: width)
    return CGSize(width: width, height: rows == 0 ? 0 : CGFloat(rows) * cell + CGFloat(rows - 1) * gap + above(rows, extra))
  }

  public func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let pitch = (bounds.width - CGFloat(columns - 1) * gap) / CGFloat(columns)
    if let spacing, let rows = spaced(subviews, width: bounds.width) {
      for (view, p) in zip(subviews, packed) {
        let last = p.row + p.rows - 1
        // A band is the whole width, exactly: as a stack's child was. Cells stand inside the inset.
        let x = p.isBand ? spacing.bandX : spacing.x(column: p.column, of: columns, width: bounds.width)
        let width = p.isBand ? spacing.bandWidth(bounds.width) : spacing.width(columns: p.columns, of: columns, width: bounds.width)
        let size = CGSize(width: width, height: rows.tops[last] + rows.heights[last] - rows.tops[p.row])
        view.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY + rows.tops[p.row]), proposal: ProposedViewSize(size))
      }
      return
    }
    let extra = taller(subviews, width: bounds.width)
    for (view, p) in zip(subviews, packed) {
      let size = CGSize(
        width: CGFloat(p.columns) * pitch + CGFloat(p.columns - 1) * gap,
        height: CGFloat(p.rows) * cell + CGFloat(p.rows - 1) * gap + (above(p.row + p.rows, extra) - above(p.row, extra)))
      let at = CGPoint(x: bounds.minX + CGFloat(p.column) * (pitch + gap), y: bounds.minY + CGFloat(p.row) * (cell + gap) + above(p.row, extra))
      view.place(at: at, proposal: ProposedViewSize(size))
    }
  }
}

/// How far a badge's centre stands inside the widget's corner.
public enum GridBadge {
  public static let inside: CGFloat = 5
}

/// A handle's touch area: its square, and `HandleReach`'s more where no − can be. `widget` is the widget's frame in the
/// handle's coordinates. The handles are drawn above the −s, so where the areas met the handle would win; they never meet.
struct HandleShape: Shape {
  let widget: CGRect
  let metrics: GridMetrics

  func path(in rect: CGRect) -> Path {
    var path = Path(rect)
    func box(_ r: CGRect) -> HandleReach.Box { HandleReach.Box(minX: r.minX, minY: r.minY, maxX: r.maxX, maxY: r.maxY) }
    if let more = HandleReach.more(
      square: box(rect), widget: box(widget), reach: metrics.feel.handleReach, badge: metrics.feel.badgeTouch,
      inside: GridBadge.inside, gap: metrics.gap)
    {
      path.addRect(CGRect(x: more.minX, y: more.minY, width: more.maxX - more.minX, height: more.maxY - more.minY))
    }
    return path
  }
}

/// How a page that spaces its bands itself lays its grid out (`WidgetGrid`'s `bandGap`, `lead` and `inset`), and how far a
/// band's − and handle stand in from its sides. The Filters page gives none.
public struct GridCardsSpacing: Sendable {
  public var bandGap: CGFloat
  public var lead: CGFloat
  public var inset: CGFloat
  public var bandBadgeInset: CGFloat
  /// How far a band's − stands below its top: into the space a band brings above its title, clear of the row above it.
  public var bandBadgeDrop: CGFloat
  /// How far a band's handle stands below its corner: into the space the next row brings above it, clear of the band's last
  /// line (a label of a card in the Pinned row, which runs to the edge).
  public var bandHandleDrop: CGFloat

  public init(
    bandGap: CGFloat, lead: CGFloat = 0, inset: CGFloat = 0, bandBadgeInset: CGFloat = 0, bandBadgeDrop: CGFloat = 0,
    bandHandleDrop: CGFloat = 0
  ) {
    self.bandBadgeDrop = bandBadgeDrop
    self.bandHandleDrop = bandHandleDrop
    self.bandGap = bandGap
    self.lead = lead
    self.inset = inset
    self.bandBadgeInset = bandBadgeInset
  }

  /// The same, as the edit geometry reads it.
  public func spacing(cell: CGFloat, gap: CGFloat) -> GridSpacing {
    GridSpacing(cell: cell, gap: gap, bandGap: bandGap, lead: lead, inset: inset)
  }
}

/// The widgets of a page on its grid, each drawn by `card` (with whether the page is in edit mode; nil draws nothing), and, in
/// edit mode, their
/// − and handles above them. Out of edit mode a long press opens the widget's menu: the page's "Edit", Size, `menu`'s items,
/// and Hide (or Remove). In edit mode a hold lifts a widget, and each one is one element for VoiceOver with the moves.
public struct GridCards<Layout: GridHolder, Card: View, Menu: View, Actions: View>: View {
  public typealias ID = Layout.ID
  let entries: [GridEntry<ID>]
  let packed: [PackedGridItem<ID>]
  let columns: Int
  let metrics: GridMetrics
  let isEditing: Bool
  let editor: GridEditor<Layout>
  let gestures: EditGestures<ID>
  let words: GridWords
  let enter: (() -> Void)?
  let spacing: GridCardsSpacing?
  let name: ((ID) -> String?)?
  let takeOff: ((ID) -> Void)?
  let keepsElements: ((ID) -> Bool)?
  let card: (GridEntry<ID>, Bool) -> Card?
  let menu: (GridEntry<ID>) -> Menu
  let actions: (GridEntry<ID>) -> Actions
  /// The bands' heights as the cards measured them, for the layers of − and handles.
  @State private var bandHeights: [ID: CGFloat] = [:]
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  /// `enter` nil: no menu out of edit mode (read-only). `spacing`: a page that spaces its bands itself. `name`: a widget's name
  /// as it is said, where its descriptor's is not (a pin's own). `takeOff`: what − and the menu's Remove do, where the page
  /// does more than the editor (unpinning). `keepsElements`: a widget whose contents stay elements of their own in edit mode
  /// (a row whose items are moved on their own), inside the widget's.
  public init(
    entries: [GridEntry<ID>], packed: [PackedGridItem<ID>], columns: Int, metrics: GridMetrics, isEditing: Bool, editor: GridEditor<Layout>,
    gestures: EditGestures<ID>, words: GridWords, enter: (() -> Void)?, spacing: GridCardsSpacing? = nil,
    name: ((ID) -> String?)? = nil, takeOff: ((ID) -> Void)? = nil, keepsElements: ((ID) -> Bool)? = nil,
    card: @escaping (GridEntry<ID>, Bool) -> Card?, @ViewBuilder menu: @escaping (GridEntry<ID>) -> Menu,
    @ViewBuilder actions: @escaping (GridEntry<ID>) -> Actions
  ) {
    self.entries = entries
    self.packed = packed
    self.columns = columns
    self.metrics = metrics
    self.isEditing = isEditing
    self.editor = editor
    self.gestures = gestures
    self.words = words
    self.enter = enter
    self.spacing = spacing
    self.name = name
    self.takeOff = takeOff
    self.keepsElements = keepsElements
    self.card = card
    self.menu = menu
    self.actions = actions
  }

  /// `measured`: a layer of views that do not measure themselves, placed at the cards' band heights.
  private func grid<Content: View>(measured: Bool = false, @ViewBuilder _ content: () -> Content) -> some View {
    WidgetGrid(
      columns: columns, cell: metrics.cell, gap: metrics.gap, bandGap: spacing?.bandGap, lead: spacing?.lead ?? 0,
      inset: spacing?.inset ?? 0, packed: packed, bandHeights: measured ? bandHeights : [:]
    ) { content() }
  }

  private func isBand(_ id: ID) -> Bool { packed.first { $0.id == id }?.isBand ?? false }

  public var body: some View {
    ZStack(alignment: .topLeading) {
      grid {
        ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
          // The card itself is modified, not an optional of it: an optional view lays its contents out a fraction of a point
          // otherwise.
          if let card = card(entry, isEditing) { item(card, entry, index) }
        }
      }
      // The − and the handles above every widget, the handles on top: where two touch areas overlap, the handle wins.
      if isEditing {
        grid(measured: true) {
          ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in badge(entry, index, isHandle: false) }
        }
        grid(measured: true) {
          ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in badge(entry, index, isHandle: true) }
        }
      }
    }
    .animation(policy.move(Motion.snappy), value: packed)
    .onGeometryChange(for: CGRect.self, of: { $0.frame(in: .global) }) { gestures.grid = $0 }
  }

  private func item(_ card: Card, _ entry: GridEntry<ID>, _ index: Int) -> some View {
    let isLifted = gestures.lift?.id == entry.id
    return card
      .opacity(isLifted ? 0 : 1)
      // The gap: where the widget will land; none while the finger is over a place outside the grid that takes it.
      .overlay { if isLifted, let lift = gestures.lift, !gestures.isOutside(lift.id, lift.finger) { DashedOutline(corner: Corner.large) } }
      .overlay {
        if gestures.resize?.id == entry.id {
          RoundedRectangle(cornerRadius: Corner.large, style: .continuous).strokeBorder(.tint, lineWidth: 2)
        }
      }
      .modifier(Jiggle(isOn: isEditing && !isLifted, phase: index.isMultiple(of: 2), feel: metrics.feel))
      .gesture(HoldTracker(hold: metrics.feel.hold, slop: metrics.feel.slop, isEnabled: isEditing) { phase, at in
        lifting(entry.id, phase, at)
      })
      .contextMenu {
        if !isEditing, let enter {
          GridMenu(entry: entry, editor: editor, words: words, enter: enter, takeOff: takeOff) { menu(entry) }
        }
      }
      .modifier(EditingWords(
        isEditing: isEditing, entry: entry, columns: columns, editor: editor, words: words, said: name?(entry.id), takeOff: takeOff,
        keeps: keepsElements?(entry.id) ?? false
      ) { actions(entry) })
      .modifier(BandMeasure(isOn: spacing != nil) { height in
        guard isBand(entry.id) else { return }
        gestures.bandHeights[entry.id] = height
        if bandHeights[entry.id] != CGFloat(height) { bandHeights[entry.id] = CGFloat(height) }
      })
  }

  private func lifting(_ id: ID, _ phase: UIGestureRecognizer.State, _ at: CGPoint) {
    switch phase {
    case .began: gestures.began(gestures.entries(editor.layout.grid.drawn { editor.shown.contains($0) }), id, at: at)
    case .changed: gestures.moved(to: at)
    case .ended: gestures.drop()
    case .cancelled, .failed: gestures.cancel()
    default: break
    }
  }

  /// A widget's − or its handle, at its corner, jiggling with it.
  @ViewBuilder private func badge(_ entry: GridEntry<ID>, _ index: Int, isHandle: Bool) -> some View {
    let widget = entry.id.grid, isLifted = gestures.lift?.id == entry.id
    let offset = metrics.feel.badgeTouch / 2 - GridBadge.inside
    let said = name?(entry.id) ?? words.name(widget.name, tr)
    // The widget's bottom-right corner, in the handle's coordinates; a band's handle hangs below it, so the band stands that
    // much higher.
    let corner = metrics.feel.badgeTouch - offset
    let drop = isBand(entry.id) && isHandle ? spacing?.bandHandleDrop ?? 0 : 0
    GeometryReader { box in
      Color.clear
        .overlay(alignment: isHandle ? .bottomTrailing : .topLeading) {
          if isLifted {
            EmptyView()
          } else if isHandle {
            if widget.sizes.count > 1 {
              EditBadge(isHandle: true, feel: metrics.feel)
                .contentShape(HandleShape(widget: CGRect(
                  x: corner - box.size.width, y: corner - drop - box.size.height, width: box.size.width, height: box.size.height),
                  metrics: metrics))
                .offset(x: offset, y: offset)
                // On the iPad, a view whose only gesture is a UIKit recognizer does not get the touch: SwiftUI never makes the
                // handle's recognizer, and the touch goes to what lies under it (the card, or a neighbour's −). A gesture of
                // SwiftUI's own makes the handle the touch's target, and its tracker then gets it as on the phone, which does
                // the work; this tap does nothing.
                .onTapGesture {}
                .gesture(HoldTracker(hold: 0, slop: .greatestFiniteMagnitude, isEnabled: true) { phase, at in
                  handle(entry, phase, at)
                })
                .accessibilityElement()
                .accessibilityLabel("\(said), \(tr(words.size))")
                .accessibilityValue(entry.size.spoken(columns: columns, words, tr))
                .accessibilityAdjustableAction { direction in
                  let sizes = widget.sizes
                  guard let at = sizes.firstIndex(of: entry.size) else { return }
                  let next = direction == .increment ? min(at + 1, sizes.count - 1) : max(at - 1, 0)
                  guard next != at else { return }
                  editor.resize(entry.id, to: sizes[next])
                  AccessibilityNotification.Announcement(sizes[next].spoken(columns: columns, words, tr)).post()
                }
                .accessibilityIdentifier("resize-\(entry.id.rawValue)")
            }
          } else {
            Button {
              Haptics.shared.play(.tick)
              withAnimation(policy.move(Motion.snappy)) { remove(entry.id) }
            } label: {
              EditBadge(isHandle: false, feel: metrics.feel)
            }
            .buttonStyle(.plain)
            .offset(x: -offset, y: -offset)
            .accessibilityLabel("\(tr(widget.removal == .hide ? words.hide : words.remove)) \(said)")
            .accessibilityIdentifier("hide-\(entry.id.rawValue)")
          }
        }
    }
      // A band spans the page: its − and handle stand in from the sides, where they can be seen and touched.
      .padding(.horizontal, isBand(entry.id) ? spacing?.bandBadgeInset ?? 0 : 0)
      .padding(.top, isBand(entry.id) && !isHandle ? spacing?.bandBadgeDrop ?? 0 : 0)
      .offset(y: isBand(entry.id) && isHandle ? spacing?.bandHandleDrop ?? 0 : 0)
      .modifier(Jiggle(isOn: isEditing && !isLifted, phase: index.isMultiple(of: 2), feel: metrics.feel))
  }

  private func remove(_ id: ID) {
    if let takeOff { takeOff(id) } else { UIWidgetGrid.takeOff(id, editor) }
  }

  private func handle(_ entry: GridEntry<ID>, _ phase: UIGestureRecognizer.State, _ at: CGPoint) {
    switch phase {
    case .began: gestures.grabbed(entry.id, size: entry.size, at: at)
    case .changed: gestures.handleMoved(to: at)
    case .ended: gestures.released()
    case .cancelled, .failed: gestures.cancel()
    default: break
    }
  }
}

/// − on a widget: into Hidden, or its entry deleted, as its descriptor says.
@MainActor func takeOff<Layout: GridHolder>(_ id: Layout.ID, _ editor: GridEditor<Layout>) {
  switch id.grid.removal {
  case .hide: editor.hide(id)
  case .remove: editor.remove(id)
  }
}

/// A widget's long-press menu: Edit, Size, the page's own items, then Hide (or Remove).
public struct GridMenu<Layout: GridHolder, Extra: View>: View {
  let entry: GridEntry<Layout.ID>
  let editor: GridEditor<Layout>
  let words: GridWords
  let enter: () -> Void
  let takeOff: ((Layout.ID) -> Void)?
  let extra: () -> Extra
  @Environment(\.strings) private var tr

  public init(
    entry: GridEntry<Layout.ID>, editor: GridEditor<Layout>, words: GridWords, enter: @escaping () -> Void,
    takeOff: ((Layout.ID) -> Void)? = nil, @ViewBuilder extra: @escaping () -> Extra
  ) {
    self.entry = entry
    self.editor = editor
    self.words = words
    self.enter = enter
    self.takeOff = takeOff
    self.extra = extra
  }

  public var body: some View {
    let widget = entry.id.grid
    Button(tr(words.editPage), systemImage: "pencil") { enter() }
    if widget.sizes.count > 1 {
      SwiftUI.Menu(tr(words.size)) {
        ForEach(widget.sizes, id: \.self) { size in
          Button {
            editor.resize(entry.id, to: size)
          } label: {
            if size == entry.size {
              Label(words.name(size.nameKey, tr), systemImage: "checkmark")
            } else {
              Text(words.name(size.nameKey, tr))
            }
          }
        }
      }
    }
    extra()
    if widget.removal == .hide {
      Button(tr(words.hide), systemImage: "eye.slash") { editor.hide(entry.id) }
    } else {
      Button(tr(words.remove), systemImage: "minus.circle") {
        if let takeOff { takeOff(entry.id) } else { editor.remove(entry.id) }
      }
    }
  }
}

/// In edit mode a widget is one element for VoiceOver, Switch Control and Full Keyboard Access: its name and size, and the
/// moves and Hide as actions, each move announced.
struct EditingWords<Layout: GridHolder, Actions: View>: ViewModifier {
  let isEditing: Bool
  let entry: GridEntry<Layout.ID>
  let columns: Int
  let editor: GridEditor<Layout>
  let words: GridWords
  /// Its name as it is said, where its descriptor's is not.
  var said: String?
  var takeOff: ((Layout.ID) -> Void)?
  /// Its contents stay elements of their own, inside it.
  var keeps = false
  let actions: () -> Actions
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    if isEditing {
      let widget = entry.id.grid, id = entry.id
      let name = said ?? words.name(widget.name, tr)
      let announce = { (position: GridPosition?) in GridEditor<Layout>.announce(position, said: name, words, tr) }
      content
        .accessibilityElement(children: keeps ? .contain : .ignore)
        .accessibilityLabel(name)
        .accessibilityValue(entry.size.spoken(columns: columns, words, tr))
        .accessibilityActions {
          Button(tr(words.moveEarlier)) { announce(editor.moveEarlier(id)) }
          Button(tr(words.moveLater)) { announce(editor.moveLater(id)) }
          Button(tr(words.moveToStart)) { announce(editor.moveToStart(id)) }
          Button(tr(words.moveToEnd)) { announce(editor.moveToEnd(id)) }
          Button(tr(widget.removal == .hide ? words.hide : words.remove)) {
            if let takeOff { takeOff(id) } else { UIWidgetGrid.takeOff(id, editor) }
          }
          actions()
        }
        .accessibilityIdentifier("widget-\(id.rawValue)")
    } else {
      content
    }
  }
}

/// A band's height as it is drawn, for the edit geometry. Off (a page without spacing), nothing is added to the card.
struct BandMeasure: ViewModifier {
  let isOn: Bool
  let measured: (Double) -> Void

  func body(content: Content) -> some View {
    if isOn {
      content.onGeometryChange(for: CGFloat.self, of: { $0.size.height }) { measured(Double($0)) }
    } else {
      content
    }
  }
}

/// The lifted copy: larger, tilted and shadowed, under the finger.
public struct GridLifted<ID: GridID, Card: View>: View {
  let gestures: EditGestures<ID>
  let card: (GridEntry<ID>) -> Card?
  @Environment(\.motionPolicy) private var policy

  /// `card`: the lifted widget's card, nil for none.
  public init(gestures: EditGestures<ID>, card: @escaping (GridEntry<ID>) -> Card?) {
    self.gestures = gestures
    self.card = card
  }

  public var body: some View {
    if let lift = gestures.lift, let entry = lift.order.first(where: { $0.id == lift.id }), let card = card(entry) {
      card
        .frame(width: lift.size.width, height: lift.size.height)
        .scaleEffect(lift.landing ? 1 : gestures.metrics.feel.lift)
        .rotationEffect(.degrees(lift.landing || policy.reduced ? 0 : gestures.metrics.feel.liftTilt))
        .shadow(color: .black.opacity(lift.landing ? 0 : 0.28), radius: 18, y: 10)
        .offset(x: lift.finger.x - lift.grab.x - gestures.scrollFrame.minX, y: lift.finger.y - lift.grab.y - gestures.scrollFrame.minY)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
  }
}

/// "Medium · 4×2" at the bottom while a handle is dragged.
public struct GridSizeLabel<ID: GridID>: View {
  let gestures: EditGestures<ID>
  let columns: Int
  let words: GridWords
  @Environment(\.strings) private var tr

  public init(gestures: EditGestures<ID>, columns: Int, words: GridWords) {
    self.gestures = gestures
    self.columns = columns
    self.words = words
  }

  public var body: some View {
    if let size = gestures.sizeLabel {
      Text(size.label(columns: columns, words, tr))
        .hintCapsule()
        .padding(.bottom, gestures.metrics.feel.labelBottom)
        .transition(.opacity)
        .accessibilityIdentifier("\(words.page)-size-label")
    }
  }
}

/// A heading of edit mode's sections.
public struct GridTitle: View {
  let key: StringKey
  @Environment(\.strings) private var tr

  public init(_ key: StringKey) { self.key = key }

  public var body: some View {
    Text(tr(key)).font(.footnote.weight(.semibold)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 4)
      .accessibilityAddTraits(.isHeader)
  }
}

/// Hidden: each widget the page offers that is off it, marked "New" when it arrived there by its `introduced` rule; a tap
/// puts it back.
public struct GridHiddenSection<Layout: GridHolder>: View {
  let editor: GridEditor<Layout>
  let words: GridWords
  /// What Hidden lists, of the layout as it is now.
  let listed: (Layout) -> [Layout.ID]
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  /// Those in the layout's Hidden that the page shows.
  public init(editor: GridEditor<Layout>, words: GridWords, isShown: @escaping (Layout.ID) -> Bool) {
    self.init(editor: editor, words: words) { $0.grid.hiddenIds(isShown) }
  }

  /// The page's own list (the Collections page adds Albums and Spaces the bar holds).
  public init(editor: GridEditor<Layout>, words: GridWords, listed: @escaping (Layout) -> [Layout.ID]) {
    self.editor = editor
    self.words = words
    self.listed = listed
  }

  public var body: some View {
    let hidden = listed(editor.layout)
    VStack(alignment: .leading, spacing: 8) {
      if !hidden.isEmpty {
        GridTitle(words.hidden)
        VStack(spacing: 0) {
          ForEach(hidden, id: \.self) { id in
            AddRow {
              Haptics.shared.play(.tick)
              withAnimation(policy.move(Motion.snappy)) { editor.restore(id) }
            } label: {
              HStack {
                Label(words.name(id.grid.name, tr), systemImage: id.grid.icon)
                if editor.layout.grid.isNew.contains(id) {
                  Text(tr(words.new)).font(.caption.weight(.semibold)).foregroundStyle(.tint)
                    .padding(.horizontal, 6).padding(.vertical, 2)
                    .background(.tint.opacity(0.15), in: .capsule)
                }
              }
            }
            .padding(.vertical, 10)
            .accessibilityLabel(words.name(id.grid.name, tr))
            .accessibilityHint(tr(words.add))
            .accessibilityIdentifier("restore-\(id.rawValue)")
          }
        }
        .padding(.horizontal, 14)
        .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
      }
    }
    .padding(.top, 20)
  }
}

/// "Reset Layout…": asks first (`gridResetConfirmation`).
public struct GridResetRow: View {
  @Binding var asks: Bool
  let words: GridWords
  @Environment(\.strings) private var tr

  public init(asks: Binding<Bool>, words: GridWords) {
    _asks = asks
    self.words = words
  }

  public var body: some View {
    Button(role: .destructive) {
      asks = true
    } label: {
      Text(tr(words.resetAsk)).frame(maxWidth: .infinity).padding(.vertical, 12)
    }
    .buttonStyle(.plain)
    .foregroundStyle(.red)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
    .padding(.top, 20)
    .accessibilityIdentifier("\(words.page)-reset")
  }
}

struct GridResetConfirmation<Layout: GridHolder>: ViewModifier {
  @Binding var isPresented: Bool
  let editor: GridEditor<Layout>
  let words: GridWords
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  func body(content: Content) -> some View {
    content.confirmationDialog(tr(words.resetMessage), isPresented: $isPresented, titleVisibility: .visible) {
      Button(tr(words.resetConfirm), role: .destructive) {
        Haptics.shared.play(.confirm)
        withAnimation(policy.move(Motion.snappy)) { editor.reset() }
      }
      .accessibilityIdentifier("\(words.page)-reset-confirm")
      Button(tr(words.cancel), role: .cancel) {}
    }
  }
}

extension View {
  /// Reset's question, and the reset once confirmed.
  public func gridResetConfirmation<Layout: GridHolder>(
    isPresented: Binding<Bool>, editor: GridEditor<Layout>, words: GridWords
  ) -> some View {
    modifier(GridResetConfirmation(isPresented: isPresented, editor: editor, words: words))
  }
}
#endif
