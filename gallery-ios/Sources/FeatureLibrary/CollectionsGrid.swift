#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline
import UIWidgetGrid

/// The Collections page's widgets on the shared grid (#1425), as `libraryLayout` arranges them. A section draws the view the
/// app registered for its size; the untouched page is every section at its default size, a band that wraps today's shelf
/// and is as tall as it measures itself, one under the other with nothing between: today's page.
///
/// Edit (beside the avatar, or "Edit page" in a menu) arranges it with the Filters page's editor and gestures
/// (`GridCards`): widgets move, change size and hide; a pin leaves the Pinned row for the page and goes back; Hidden and
/// Reset Layout stand below. Each change is saved at once (`CollectionsEditing`), and undone by a shake.
public struct CollectionsGrid: View {
  private let model: LibraryModel
  private let editing: CollectionsEditing
  private let views: CollectionsViews
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @State private var width: CGFloat = 0
  @Environment(\.dynamicTypeSize) private var typeSize
  @Environment(\.undoManager) private var undoManager
  @Environment(\.motionPolicy) private var policy

  public init(
    _ model: LibraryModel, editing: CollectionsEditing, views: CollectionsViews, thumbs: Thumbs, open: @escaping (Route) -> Void
  ) {
    self.model = model
    self.editing = editing
    self.views = views
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    @Bindable var editing = editing
    let context = model.layoutContext
    let shown = model.layout.isShown(context)
    let isEditing = editing.isEditing
    // As the Filters page: four columns on a phone, two at accessibility sizes, more on a wider screen. Only cells use them.
    let columns = GridColumns.columns(
      width: max(0, width - 2 * Self.inset), gap: Approved.Search.gap, isLargeText: typeSize.isAccessibilitySize)
    let drawn = model.layout.grid.inPackedOrder(columns: columns, shown).drawn(shown)
    let entries = editing.gestures.entries(drawn)
    let packed = CollectionsLayout.pack(entries, columns: columns)
    let card = CollectionsCard(model: model, views: views, thumbs: thumbs, open: open)
    VStack(alignment: .leading, spacing: 0) {
      // No gap above a band: a shelf brings its own space above its title, as in today's stack. A card brings none: a shelf's
      // space stands above a row of them, and they stand in from the sides as the shelves' contents do.
      GridCards(
        entries: entries, packed: packed, columns: columns, cell: Approved.Search.cell, isEditing: isEditing, editor: editing.editor,
        gestures: editing.gestures, words: .collections, enter: editing.canEdit ? { enter() } : nil, spacing: Self.spacing,
        name: { name($0) }, takeOff: { takeOff($0) }, keepsElements: { $0 == .section(.pinned) }
      ) { entry, isEditing in
        card.view(entry, isEditing: isEditing)
      } menu: { entry in
        if case let .pin(text) = entry.id, editing.canPutBack {
          Button(tr(S.library_put_back_in_row), systemImage: "pin") { editing.putBack(text) }
        }
      } actions: { entry in
        if case let .pin(text) = entry.id, editing.canPutBack {
          Button(tr(S.library_put_back_in_row)) { editing.putBack(text) }
        }
      }
      if isEditing {
        Group {
          GridHiddenSection(editor: editing.editor, words: .collections, isShown: shown)
          GridResetRow(asks: $editing.asksReset, words: .collections)
        }
        .padding(.horizontal, 16)
        .transition(.opacity)
      }
    }
    .environment(editing)
    .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { width = $0 }
    .sheet(isPresented: $editing.isAdding) {
      PinSheet(model: model, thumbs: thumbs, pin: { editing.add($0) }) { editing.isAdding = false }
    }
    .gridResetConfirmation(isPresented: $editing.asksReset, editor: editing.editor, words: .collections)
    .onChange(of: model.layout, initial: true) { editing.sync() }
    .onChange(of: model.shownWidgets, initial: true) { editing.sync() }
    .onChange(of: columns, initial: true) { _, now in
      editing.editor.columns = now
      editing.gestures.columns = now
    }
    .onChange(of: policy, initial: true) { _, now in editing.gestures.policy = now }
    .onAppear { connect() }
    .onChange(of: undoManager) { _, now in editing.editor.undo = now }
    // Another tab, or a page pushed: edit mode ends.
    .onDisappear { editing.leave() }
  }

  @Environment(\.strings) private var tr

  /// How far cells stand in from each side: the shelves' margin.
  static let inset: CGFloat = 18

  /// The page's spacing: bands carry their own, cards a lead under a band; a band's − and handle stand in from its sides, the
  /// − in the space above its title and the handle below its last line.
  static let spacing = GridCardsSpacing(
    bandGap: 0, lead: ShelfTitle.above, inset: inset, bandBadgeInset: 28, bandBadgeDrop: 10, bandHandleDrop: 18)

  private func connect() {
    let editing = editing, gestures = editing.gestures
    editing.editor.undo = undoManager
    gestures.cell = Approved.Search.cell
    gestures.spacing = Self.spacing.spacing(cell: Approved.Search.cell, gap: Approved.Search.gap)
    gestures.dropped = { [weak editing] order in editing?.drop(order) }
    gestures.resized = { [weak editing] id, size in editing?.editor.resize(id, to: size) }
    gestures.stepped = { [weak editing] id in editing?.editor.stepSize(id) }
    gestures.dropsOutside = { [weak editing] id, finger in editing?.dropOnRow(id, at: finger) ?? false }
    gestures.isOutside = { [weak editing] id, finger in
      guard case .pin = id, let editing else { return false }
      return editing.isOverRow(finger)
    }
  }

  private func enter() {
    Haptics.shared.play(.tick)
    withAnimation(policy.fade()) { editing.enter() }
  }

  /// A pin widget is said by its page's name, not as "Pinned".
  private func name(_ id: CollectionsWidgetID) -> String? {
    guard case let .pin(text) = id, let route = Pins.read([text]).first else { return nil }
    return model.face(route)?.label
  }

  /// − on a pin widget unpins it; on a section, Hidden.
  private func takeOff(_ id: CollectionsWidgetID) {
    switch id {
    case let .pin(text): editing.unpin(text)
    case .section: editing.editor.hide(id)
    }
  }
}

/// One widget's contents: the view the app registered for a section at its size (else its default size's), or a pin's
/// widget. In edit mode they do nothing: a touch reaches the grid's hold, not a shelf's buttons. The Pinned row is the one
/// exception: its pins are lifted on their own.
@MainActor struct CollectionsCard {
  let model: LibraryModel
  let views: CollectionsViews
  let thumbs: Thumbs
  let open: (Route) -> Void

  func view(_ entry: GridEntry<CollectionsWidgetID>, isEditing: Bool) -> some View {
    // Always one view, even where the shelf draws nothing: the grid pairs its views with the packed entries in order.
    VStack(alignment: .leading, spacing: 0) { widget(entry) }
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("collections-\(entry.id.rawValue)")
      .overlay { if isEditing, entry.id != .section(.pinned) { Color.clear.contentShape(.rect) } }
      .background { if isEditing, entry.id == .section(.pinned) { Color.clear.contentShape(.rect) } }
  }

  private func widget(_ entry: GridEntry<CollectionsWidgetID>) -> AnyView {
    switch entry.id {
    case let .section(section):
      let draw = views.view(section, entry.size) ?? views.view(section, CollectionsCatalogue.widget(section).defaultSize)
      return draw?() ?? AnyView(EmptyView())
    case let .pin(text):
      return AnyView(PinWidget(model: model, thumbs: thumbs, text: text, size: entry.size, open: open))
    }
  }
}

extension GridWords {
  /// The Collections page's: the Filters page's words where they mean the same, and its own for Edit, Unpin and Reset.
  static let collections = GridWords(
    name: { key, tr in S.named(key).map { tr($0) } ?? key }, editPage: S.library_edit_page, size: S.size, hide: S.search_edit_hide,
    remove: S.library_unpin, sizeLabel: S.search_edit_size_label, sizeValue: S.search_edit_size_value,
    position: S.search_edit_position, moveEarlier: S.library_move_earlier, moveLater: S.library_move_later,
    moveToStart: S.search_edit_move_to_start, moveToEnd: S.search_edit_move_to_end, hidden: S.search_edit_hidden,
    new: S.search_edit_new, add: S.add, resetAsk: S.search_edit_reset_layout_ask, resetMessage: S.library_reset_message,
    resetConfirm: S.search_edit_reset_layout, cancel: S.cancel, page: "collections")
}

/// What edit mode needs of the Library's scroll view: where it scrolls (autoscroll), its frame, the lifted copy over it and
/// the size label while a handle is dragged.
public struct CollectionsScroll: ViewModifier {
  let editing: CollectionsEditing
  let card: CollectionsCard
  @Environment(\.dynamicTypeSize) private var typeSize

  public init(_ editing: CollectionsEditing, views: CollectionsViews, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.editing = editing
    card = CollectionsCard(model: editing.model, views: views, thumbs: thumbs, open: open)
  }

  public func body(content: Content) -> some View {
    @Bindable var gestures = editing.gestures
    content
      .scrollPosition($gestures.position)
      .onScrollGeometryChange(for: ScrollGeometry.self, of: { $0 }) { _, now in gestures.scroll = now }
      .onGeometryChange(for: CGRect.self, of: { $0.frame(in: .global) }) { gestures.scrollFrame = $0 }
      .overlay(alignment: .topLeading) {
        GridLifted(gestures: gestures) { entry in card.view(entry, isEditing: true) }.environment(editing)
      }
      .overlay(alignment: .bottom) { GridSizeLabel(gestures: gestures, columns: editing.editor.columns, words: .collections) }
  }
}

/// Beside the account's picture: Edit; in edit mode, + (what may be pinned) and Done.
public struct CollectionsHeaderButtons: View {
  let editing: CollectionsEditing
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ editing: CollectionsEditing) { self.editing = editing }

  /// How far past its glass a header button takes a touch: the + is 32 points, so 44 with this all round.
  static let reach: CGFloat = 6

  public var body: some View {
    HStack(spacing: 8) {
      if editing.isEditing {
        if editing.model.canPin {
          Button {
            Haptics.shared.play(.tick)
            editing.isAdding = true
          } label: {
            Image(systemName: "plus").font(.body.weight(.semibold)).frame(height: 22)
          }
          .buttonStyle(.glass)
          .buttonBorderShape(.circle)
          // A 44-point square of touch around the 32-point glass: the header stands over the system's bar, and a tap that
          // misses the + lands on that bar, which scrolls the page to its top.
          .contentShape(.rect.inset(by: -Self.reach))
          .accessibilityLabel(tr(S.library_pin_something))
          .accessibilityIdentifier("collections-add")
        }
        Button {
          withAnimation(policy.fade()) { editing.leave() }
        } label: {
          Text(tr(S.done)).font(.body.weight(.semibold))
        }
        .buttonStyle(.glassProminent)
        // As the +: 44 points tall to touch, not the glass's 34.
        .contentShape(.rect.inset(by: -Self.reach))
        .accessibilityIdentifier("collections-done")
      } else if !shell.readOnly, editing.canEdit {
        Button {
          Haptics.shared.play(.tick)
          withAnimation(policy.fade()) { editing.enter() }
        } label: {
          Text(tr(S.edit)).font(.body.weight(.medium))
        }
        .buttonStyle(.glass)
        .accessibilityIdentifier("collections-edit")
      }
    }
  }
}
#endif
