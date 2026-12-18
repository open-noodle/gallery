#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline
import UIWidgetGrid

/// The Filters page: every filter as a widget on a grid of four columns (more on a wide screen), where
/// `SearchLayout`'s packer puts it. Values inside a widget apply at once; anywhere else on it opens its picker over the page; a toggle toggles. It opens
/// with the system zoom from the Filters button, and "Show N photos" closes it onto the results. It names no widget: it
/// draws the layout through the catalogue and `SearchWidgetCards`.
///
/// Edit (or a widget's menu, or a long press on a quick filter) arranges it: widgets move, change size and hide; the quick
/// filters of the search bar are arranged above them; Hidden and Reset Layout below. Each change is saved at once
/// (`LayoutEditor`), and undone by a shake.
struct FiltersPage: View {
  let model: SearchSessionModel
  let close: () -> Void
  /// A widget's picker, over the page.
  @State private var sheet: SearchSheet?
  @State private var isEditing: Bool
  @State private var editor: LayoutEditor
  @State private var gestures = EditGestures<SearchWidgetID>(metrics: .filters(cell: Approved.Search.cell))
  /// The quick filter + list is open.
  @State private var addsQuick = false
  /// An add the full bar refused: the note says why, in red.
  @State private var refused = false
  @State private var asksReset = false
  /// The page's width: a wider screen has more columns.
  @State private var width: CGFloat = 0
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var type
  @Environment(\.motionPolicy) private var policy
  @Environment(\.undoManager) private var undoManager
  @ScaledMetric(relativeTo: .footnote) private var cell: CGFloat = Approved.Search.cell

  init(model: SearchSessionModel, startsEditing: Bool = false, close: @escaping () -> Void) {
    self.model = model
    self.close = close
    _isEditing = State(initialValue: startsEditing)
    _editor = State(initialValue: LayoutEditor(model.layout) { [model] in model.save($0) })
  }

  var body: some View {
    // Four columns on a phone, two at accessibility text sizes, more on a wider screen; the saved layout stays as it is
    //.
    let columns = SearchLayout.columns(width: max(0, width - 32), gap: Approved.Search.gap, isLargeText: type.isAccessibilitySize)
    let states = model.pageStates
    let entries = gestures.entries(editor.layout.drawn { states[$0] != nil })
    let packed = SearchLayout.pack(entries, columns: columns)
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 0) {
          if isEditing { quickSection(states).transition(.opacity) }
          grid(entries, packed, states, columns).zIndex(1)
          if isEditing {
            GridHiddenSection(editor: editor, words: .filters) { states[$0] != nil }
            GridResetRow(asks: $asksReset, words: .filters)
          }
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .padding(.bottom, 16)
        .frame(minHeight: gestures.scroll.map { $0.containerSize.height - $0.contentInsets.top - $0.contentInsets.bottom }, alignment: .top)
        // In edit mode a tap on empty space leaves it.
        .contentShape(.rect)
        .onTapGesture { if isEditing { leave() } }
      }
      .scrollPosition($gestures.position)
      .onScrollGeometryChange(for: ScrollGeometry.self, of: { $0 }) { _, now in gestures.scroll = now }
      .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { width = $0 }
      .onGeometryChange(for: CGRect.self, of: { $0.frame(in: .global) }) { gestures.scrollFrame = $0 }
      .overlay(alignment: .topLeading) {
        GridLifted(gestures: gestures) { entry in
          states[entry.id].map { state in WidgetCard(model: model, entry: entry, state: state, isEditing: true) { _ in } }
        }
      }
      .overlay(alignment: .bottom) { GridSizeLabel(gestures: gestures, columns: columns, words: .filters) }
      .animation(policy.fade(Motion.quick), value: gestures.sizeLabel)
      .accessibilityIdentifier("filters-page")
      .pageColor()
      .navigationTitle(tr(S.filters))
      .inlineTitle()
      .toolbar { toolbar }
      .safeAreaInset(edge: .bottom) { if !isEditing { show } }
      .background { if isEditing { escape } }
    }
    // A drag in edit mode must not close the page.
    .interactiveDismissDisabled(isEditing)
    .sheet(item: $sheet) { shown in
      if case let .picker(id) = shown { PickerSheet(model: model, widget: id.descriptor) { sheet = nil } }
    }
    .gridResetConfirmation(isPresented: $asksReset, editor: editor, words: .filters)
    .onChange(of: Set(states.keys), initial: true) { _, now in editor.shown = now }
    .onChange(of: columns, initial: true) { _, now in
      editor.columns = now
      gestures.columns = now
    }
    .onChange(of: cell, initial: true) { _, now in gestures.metrics = .filters(cell: now) }
    .onChange(of: policy, initial: true) { _, now in gestures.policy = now }
    .onAppear {
      editor.undo = undoManager
      gestures.dropped = { [editor] order in editor.arrange(order) }
      gestures.resized = { [editor] id, size in editor.resize(id, to: size) }
      gestures.stepped = { [editor] id in editor.stepSize(id) }
    }
    .onChange(of: undoManager) { _, now in editor.undo = now }
  }

  @ToolbarContentBuilder private var toolbar: some ToolbarContent {
    if !isEditing, model.session.map({ !$0.state.filters.isEmpty }) == true {
      ToolbarItem(placement: .cancellationAction) {
        Button(tr(S.clear)) {
          Haptics.shared.play(.tick)
          model.filters { $0 = SearchFilters() }
        }
        .accessibilityIdentifier("filters-clear")
      }
    }
    if isEditing {
      ConfirmButton { leave() }
    } else {
      ToolbarItem(placement: .primaryAction) {
        Button(tr(S.edit)) { enter() }.accessibilityIdentifier("filters-edit")
      }
    }
  }

  /// Escape on a keyboard leaves edit mode.
  private var escape: some View {
    Button(tr(S.done)) { leave() }.keyboardShortcut(.cancelAction).opacity(0).accessibilityHidden(true)
  }

  private func enter() {
    Haptics.shared.play(.tick)
    withAnimation(policy.fade()) { isEditing = true }
  }

  private func leave() {
    guard !gestures.isBusy else { return }
    withAnimation(policy.fade()) {
      isEditing = false
      addsQuick = false
      refused = false
    }
  }

  /// Floating at the bottom: closes the page onto the results.
  private var show: some View {
    Button {
      Haptics.shared.play(.tick)
      close()
    } label: {
      Text(model.isBusy ? tr(S.search_mode_searching) : tr(S.search_mode_show_photos, ["count": .number(model.total ?? 0)]))
        .monospacedDigit()
        .contentTransition(policy.reduced ? .opacity : .numericText(value: Double(model.total ?? 0)))
        .animation(policy.move(Motion.snappy), value: model.total)
    }
    .button(.main)
    .keyboardShortcut(.cancelAction)
    .padding(.bottom, Approved.Search.bottom)
    .accessibilityIdentifier("filters-show")
  }

  // MARK: The widgets

  private func grid(
    _ entries: [WidgetEntry], _ packed: [PackedWidget], _ states: [SearchWidgetID: SearchWidgetState], _ columns: Int
  ) -> some View {
    GridCards(
      entries: entries, packed: packed, columns: columns, metrics: .filters(cell: cell), isEditing: isEditing, editor: editor, gestures: gestures,
      words: .filters, enter: enter
    ) { entry, isEditing in
      states[entry.id].map { state in WidgetCard(model: model, entry: entry, state: state, isEditing: isEditing) { sheet = .picker($0) } }
    } menu: { entry in
      menu(entry)
    } actions: { _ in
      EmptyView()
    }
  }

  /// How far a badge's centre stands inside the widget's corner.
  static let badgeInside = GridBadge.inside

  /// A widget's long-press menu: the grid's, with the quick bar's item before Hide.
  @ViewBuilder private func menu(_ entry: WidgetEntry) -> some View {
    if editor.layout.quickIds.contains(entry.id) {
      Button(tr(S.search_edit_remove_from_bar), systemImage: "minus.circle") { editor.removeQuick(entry.id) }
    } else {
      Button(tr(S.search_edit_add_to_bar), systemImage: "plus.circle") { addQuick(entry.id) }.disabled(editor.isQuickFull)
    }
  }

  // MARK: Quick filters, Hidden, Reset

  private func addQuick(_ id: SearchWidgetID) {
    if editor.addQuick(id) {
      Haptics.shared.play(.tick)
    } else {
      Haptics.shared.play(.reject)
      withAnimation(policy.fade()) { refused = true }
    }
  }

  private func quickSection(_ states: [SearchWidgetID: SearchWidgetState]) -> some View {
    let addable = SearchWidgetID.allCases.filter { states[$0] != nil && !editor.layout.quickIds.contains($0) }
    return VStack(alignment: .leading, spacing: 8) {
      title(S.search_edit_quick_title)
      QuickEditRow(editor: editor, canAdd: !addable.isEmpty, addsQuick: $addsQuick)
      if addsQuick, !addable.isEmpty {
        VStack(spacing: 0) {
          ForEach(addable, id: \.self) { id in
            AddRow(isFull: editor.isQuickFull) { addQuick(id) } label: { row(id) }
              .padding(.vertical, 10)
              .accessibilityLabel(SearchWords.key(id.descriptor.name, tr))
              .accessibilityHint(tr(S.add))
              .accessibilityIdentifier("quick-add-\(id.rawValue)")
          }
        }
        .padding(.horizontal, 14)
        .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
      }
      if editor.isQuickFull {
        LimitNote(tr(S.search_edit_quick_full, ["count": .number(SearchQuickBar.most)]), isRefused: refused)
          .font(.footnote)
          .padding(.horizontal, 4)
          .accessibilityIdentifier("filters-quick-full")
      }
      title(S.search_edit_widgets).padding(.top, 10)
    }
    .padding(.bottom, 12)
    .onChange(of: editor.isQuickFull) { _, full in if !full { refused = false } }
  }

  private func title(_ key: StringKey) -> some View { GridTitle(key) }

  private func row(_ id: SearchWidgetID) -> some View {
    Label(SearchWords.key(id.descriptor.name, tr), systemImage: id.descriptor.icon)
  }
}

/// The search bar's quick filters in edit mode: the Filters button fixed first, then each icon with its −, moved by the same
/// hold, lift and gap as the widgets along one line; + opens the list of the others while the bar has room.
private struct QuickEditRow: View {
  let editor: LayoutEditor
  let canAdd: Bool
  @Binding var addsQuick: Bool
  @State private var lift: Lift?
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  private struct Lift {
    let id: SearchWidgetID
    let start: Int
    let from: CGFloat
    var finger: CGFloat
    var order: [SearchWidgetID]
    var gap: GapChooser
  }

  static let side: CGFloat = 44, spacing: CGFloat = 10
  private var pitch: CGFloat { Self.side + Self.spacing }

  var body: some View {
    let order = lift?.order ?? editor.quick
    HStack(spacing: Self.spacing) {
      Image(systemName: "line.3.horizontal.decrease").font(.system(size: 18, weight: .semibold)).foregroundStyle(.secondary)
        .frame(width: Self.side, height: Self.side)
        .accessibilityHidden(true)
      ForEach(Array(order.enumerated()), id: \.element) { index, id in icon(id, index, order.count) }
      if canAdd, !editor.isQuickFull, lift == nil {
        Button {
          Haptics.shared.play(.tick)
          withAnimation(policy.fade()) { addsQuick.toggle() }
        } label: {
          Image(systemName: "plus").font(.system(size: 20, weight: .medium)).foregroundStyle(.tint)
            .frame(width: Self.side, height: Self.side).contentShape(.circle)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(S.add))
        .accessibilityIdentifier("quick-add")
      }
      Spacer(minLength: 0)
    }
    .padding(.horizontal, 10)
    .padding(.vertical, 8)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
    .overlay(alignment: .leading) { copy }
    .animation(policy.move(Motion.snappy), value: order)
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("filters-quick")
  }

  private func icon(_ id: SearchWidgetID, _ index: Int, _ count: Int) -> some View {
    let widget = id.descriptor, isLifted = lift?.id == id
    return ZStack {
      if isLifted {
        DashedOutline(corner: Self.side / 2)
      } else {
        Circle().fill(.fill.tertiary)
        Image(systemName: widget.icon).font(.system(size: 18, weight: .medium))
      }
    }
    .frame(width: Self.side, height: Self.side)
    .overlay(alignment: .topLeading) {
      if !isLifted {
        Button {
          Haptics.shared.play(.tick)
          editor.removeQuick(id)
        } label: {
          EditBadge(isHandle: false, feel: GridMetrics.Feel.approved)
        }
        .buttonStyle(.plain)
        .offset(x: -Approved.Search.badgeTouch / 2 + 4, y: -Approved.Search.badgeTouch / 2 + 4)
        .accessibilityLabel("\(tr(S.remove)) \(SearchWords.key(widget.name, tr))")
        .accessibilityIdentifier("quick-remove-\(id.rawValue)")
      }
    }
    .modifier(Jiggle(isOn: !isLifted, phase: index.isMultiple(of: 2), feel: GridMetrics.Feel.approved))
    .contentShape(.circle)
    .onTapGesture {}
    .gesture(HoldTracker(hold: Approved.Search.hold, slop: Approved.Search.slop, isEnabled: true) { phase, at in
      moving(id, phase, at.x)
    })
    .accessibilityElement(children: .contain)
    .accessibilityLabel(SearchWords.key(widget.name, tr))
    .accessibilityActions {
      Button(tr(S.library_move_earlier)) { LayoutEditor.announce(editor.quickEarlier(id), widget, tr) }
      Button(tr(S.library_move_later)) { LayoutEditor.announce(editor.quickLater(id), widget, tr) }
      Button(tr(S.search_edit_move_to_start)) { LayoutEditor.announce(editor.quickToStart(id), widget, tr) }
      Button(tr(S.search_edit_move_to_end)) { LayoutEditor.announce(editor.quickToEnd(id), widget, tr) }
      Button(tr(S.remove)) { editor.removeQuick(id) }
    }
    .accessibilityIdentifier("quick-edit-\(id.rawValue)")
  }

  /// The lifted icon, under the finger along the row.
  @ViewBuilder private var copy: some View {
    if let lift {
      ZStack {
        Circle().fill(.background.secondary)
        Circle().fill(.fill.tertiary)
        Image(systemName: lift.id.descriptor.icon).font(.system(size: 18, weight: .medium))
      }
      .frame(width: Self.side, height: Self.side)
      .scaleEffect(Approved.Search.lift)
      .shadow(color: .black.opacity(0.25), radius: 10, y: 6)
      .offset(x: 10 + pitch * CGFloat(lift.start + 1) + (lift.finger - lift.from))
      .allowsHitTesting(false)
    }
  }

  private func moving(_ id: SearchWidgetID, _ phase: UIGestureRecognizer.State, _ x: CGFloat) {
    switch phase {
    case .began:
      guard let at = editor.quick.firstIndex(of: id) else { return }
      Haptics.shared.play(.dragStart)
      lift = Lift(
        id: id, start: at, from: x, finger: x, order: editor.quick,
        gap: GapChooser(at: at, lead: Approved.Search.gapLead, delay: Approved.Search.gapDelay))
    case .changed:
      guard var lift, let at = lift.order.firstIndex(of: id) else { return }
      lift.finger = x
      let centre = CGFloat(lift.start) * pitch + (x - lift.from)
      let distances = lift.order.indices.map { Double(abs(centre - CGFloat($0) * pitch)) }
      if lift.gap.update(distances, now: CACurrentMediaTime()) {
        Haptics.shared.play(.fastTick)
        lift.order.remove(at: at)
        lift.order.insert(id, at: lift.gap.index)
      }
      self.lift = lift
    case .ended:
      guard let lift else { return }
      Haptics.shared.play(.end)
      self.lift = nil
      if let to = lift.order.firstIndex(of: id), to != lift.start { editor.moveQuick(id, to: to) }
    case .cancelled, .failed: lift = nil
    default: break
    }
  }
}

/// One widget: the app's card, filled with the accent while its filter is on, greyed while the other filters leave it
/// nothing (#910). A tap anywhere but on a value opens its picker, or toggles a toggle.
struct WidgetCard: View {
  let model: SearchSessionModel
  let entry: WidgetEntry
  let state: SearchWidgetState
  /// In edit mode a widget is inert: its contents and a tap on it do nothing.
  var isEditing = false
  let open: (SearchWidgetID) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme

  var body: some View {
    let widget = entry.id.descriptor
    let ink = Color.on(rgb: accent.rgb(scheme))
    let c = WidgetContext(model: model, widget: widget, size: entry.size, isActive: state.isActive, ink: ink) { tap(widget) }
    // Exactly its cells, whatever its contents would like: what does not fit is cut, never pushed onto the next widget.
    Color.clear
      .overlay(alignment: .topLeading) {
        SearchWidgetCards.content(c)
          .padding(entry.size == .tile ? EdgeInsets(top: 6, leading: 6, bottom: 6, trailing: 6) : EdgeInsets(top: 9, leading: 11, bottom: 9, trailing: 11))
          // The − covers the corner: in edit mode the name starts clear of it, at every text size.
          .padding(.leading, isEditing && entry.size != .tile ? Self.editInset : 0)
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
          .allowsHitTesting(!isEditing)
      }
      .clipShape(.rect(cornerRadius: Corner.large))
      .foregroundStyle(state.isActive ? AnyShapeStyle(ink) : AnyShapeStyle(.primary))
      // On the accent, what is chosen inside stands out in the contents' colour.
      .tint(state.isActive ? ink : accent.color)
      .background(state.isActive ? AnyShapeStyle(accent.color) : AnyShapeStyle(.background.secondary), in: .rect(cornerRadius: Corner.large))
      .contentShape(.rect(cornerRadius: Corner.large))
      .onTapGesture { tap(widget) }
      .disabled(!state.isEnabled && !isEditing)
      .opacity(state.isEnabled ? 1 : 0.4)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("widget-\(widget.id.rawValue)")
  }

  /// The − reaches half its size past its centre, which stands `badgeInside` in from the corner: past the card's margin of
  /// 11 pt by that much, plus 3 pt of room.
  static let editInset = Approved.Search.badge / 2 + FiltersPage.badgeInside - 11 + 3

  private func tap(_ widget: SearchWidget) {
    guard state.isEnabled, !isEditing else { return }
    Haptics.shared.play(.tick)
    if widget.kind == .toggle { model.flip(widget) } else { open(widget.id) }
  }
}

/// What a widget's contents draw from: the open search, the widget at its size, and how it shows.
@MainActor struct WidgetContext {
  let model: SearchSessionModel
  let widget: SearchWidget
  let size: WidgetSize
  let isActive: Bool
  /// The contents' colour on the accent.
  let ink: Color
  /// What a tap elsewhere on the widget does: its picker, or a toggle's flip.
  let open: () -> Void

  var filters: SearchFilters { model.session?.state.filters ?? SearchFilters() }
  var options: SearchOptions { model.options.options }
  /// Nil while its list is on its way.
  var all: [WidgetOption]? { widget.options(options) }
  var chosen: Set<String> { widget.selected(filters) }

  func pick(_ option: WidgetOption) {
    Haptics.shared.play(.tick)
    model.select(option, in: widget)
  }
}

/// A widget's own contents at a size its descriptor declares custom (`content: .custom`).
struct WidgetContent {
  let draw: @MainActor (WidgetContext) -> AnyView
}

/// The contents of the widgets that have their own at some size; every other size draws the generic contents of that size.
/// Adding a widget adds a line here only if it draws something of its own.
@MainActor enum SearchWidgetCards {
  static let views: SearchWidgetViews<WidgetContent> = {
    var views = SearchWidgetViews<WidgetContent>()
    for size in [WidgetSize.small, .medium, .large] {
      views.register(.people, size, WidgetContent { AnyView(PeopleWidget(c: $0)) })
      views.register(.when, size, WidgetContent { AnyView(WhenWidget(c: $0)) })
      views.register(.places, size, WidgetContent { AnyView(PlacesWidget(c: $0)) })
    }
    views.register(.rating, .row, WidgetContent { AnyView(RatingWidget(c: $0)) })
    views.register(.text, .row, WidgetContent { AnyView(TextWidget(c: $0)) })
    return views
  }()

  static func content(_ c: WidgetContext) -> AnyView {
    views.content(c.widget, c.size) { _ in WidgetContent { AnyView(GenericWidget(c: $0)) } }.draw(c)
  }
}

extension GridMetrics {
  /// The Filters page's grid: `cell` (its height at the standard text size, scaled with the footnote style) and its gap, with
  /// the approved feel.
  static func filters(cell: CGFloat) -> GridMetrics { GridMetrics(cell: cell, gap: Approved.Search.gap, feel: .approved) }
}
#endif
