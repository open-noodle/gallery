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

/// Favorites, Videos, Recently added: each where it has photos, a block of its size while that is not known; the row goes when
/// none has any (empty sections are hidden). Under large type one under the other.
public struct QuickTiles: View {
  private let model: LibraryModel
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @Environment(\.dynamicTypeSize) private var type
  @Environment(\.strings) private var tr

  public init(_ model: LibraryModel, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.model = model
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    let lists = LibraryModel.quick.map { ($0, model.summary($0)) }
    if !lists.allSatisfy({ $0.1?.count == 0 }) {
      let layout = type.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 10))
      layout {
        ForEach(lists, id: \.0) { list, summary in
          if let summary {
            if summary.count > 0 { tile(list, summary) }
          } else {
            RoundedRectangle(cornerRadius: Corner.large, style: .continuous).fill(.quaternary).frame(height: 104).frame(maxWidth: .infinity)
          }
        }
      }
      .padding(.horizontal, 18).padding(.top, ShelfTitle.above)
    }
  }

  private func tile(_ list: LibraryList, _ summary: ListSummary) -> some View {
    let title = tr(LibraryModel.title(list))
    return Button { open(.photoList(list)) } label: {
      Captioned(
        // No symbol, as the prototype's tiles: three abreast leave a word no room beside one.
        thumbs: thumbs, cover: summary.cover, color: summary.color, title: title, sub: summary.count.formatted()
      )
      .frame(height: 104).frame(maxWidth: .infinity)
      .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
      .contentShape(.rect(cornerRadius: Corner.large))
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(title)
    .accessibilityValue(tr(S.items_count, ["count": .number(summary.count)]))
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("quick-\(list.rawValue)")
  }
}

/// The pinned row: what the user chose, and a place to pin more. A long press opens a pin's own menu (place it on the page,
/// unpin it, edit the page); VoiceOver's actions also move it along the row. A pin whose page is gone is not shown and keeps
/// its place. At the Collections page's medium size its cards are twice as large (#1425).
///
/// In edit mode each pin is lifted on its own: carried along the row it moves there; carried out onto the page it becomes a
/// widget of its own (the grid takes the drag over); a pin widget dropped on the row comes back into it. The row stays, empty,
/// as the place to drop pins on, and its "+" is the header's.
public struct PinnedRow: View {
  private let model: LibraryModel
  private let thumbs: Thumbs
  private let isLarge: Bool
  private let open: (Route) -> Void
  @State private var adding = false
  /// A pin held in edit mode, while it is still the row's.
  @State private var lift: RowLift?
  @Environment(CollectionsEditing.self) private var editing: CollectionsEditing?
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @ScaledMetric(relativeTo: .body) private var small: CGFloat = 86

  public init(_ model: LibraryModel, thumbs: Thumbs, isLarge: Bool = false, open: @escaping (Route) -> Void) {
    self.model = model
    self.thumbs = thumbs
    self.isLarge = isLarge
    self.open = open
  }

  private var side: CGFloat { isLarge ? small * 2 : small }

  /// A pin of the row under the finger: where it was taken, where it is, the row's order with it where it would land, and
  /// whether the grid has taken it over (it left the row).
  private struct RowLift {
    let pin: String
    let from: CGPoint
    let card: CGRect
    var finger: CGPoint
    var order: [String]
    var isOut = false
  }

  public var body: some View {
    let isEditing = editing?.isEditing ?? false
    // The pins with a widget of their own on the page are drawn there, not here; one carried out of the row is the grid's.
    let all = model.rowPins
    let shown = arranged(all, isEditing)
    let canPin = model.canPin && !model.services.isReadOnly()
    // Every pin on the page: no row out of edit mode. No pins at all: the "+" as today.
    let allPlaced = all.isEmpty && !model.pins.isEmpty
    if isEditing || !shown.isEmpty || (canPin && !allPlaced) {
      VStack(alignment: .leading, spacing: 0) {
        ShelfTitle(tr(S.library_pinned))
        ScrollView(.horizontal, showsIndicators: false) {
          HStack(alignment: .top, spacing: 12) {
            // A pin carried over the row from the page shows where it would go; an empty row in edit mode, where pins go.
            let at = isEditing ? dropIndex() ?? (shown.isEmpty ? 0 : nil) : nil
            ForEach(Array(shown.enumerated()), id: \.element.0) { index, pin in
              if index == at { slot }
              card(pin.0, pin.1, isFirst: index == 0, isLast: index == shown.count - 1, isEditing: isEditing)
            }
            if let at, at >= shown.count { slot }
            if !isEditing, canPin { add }
          }
          .padding(.horizontal, 18)
          .animation(policy.move(Motion.snappy), value: shown.map(\.0))
        }
        .scrollClipDisabled()
      }
      .overlay(alignment: .topLeading) { copy }
      .modifier(RowFrame(isOn: editing != nil) { editing?.rowFrame = $0 })
      .onDisappear { editing?.rowFrame = .zero }
      .sheet(isPresented: $adding) { PinSheet(model: model, thumbs: thumbs) { adding = false } }
    }
  }

  /// The row's pins as they stand now: in the lifted order while one is carried along it. One the grid carries stays, drawn
  /// as nothing: its card holds the finger's gesture, which ends if the card goes.
  private func arranged(_ all: [(Route, PinFace)], _ isEditing: Bool) -> [(Route, PinFace)] {
    guard isEditing, let lift, !lift.isOut else { return all }
    let byText = Dictionary(all.map { (Pins.write([$0.0]).first ?? "", $0) }) { a, _ in a }
    return lift.order.compactMap { byText[$0] }
  }

  /// Where a pin carried over the row from the page would go in it; nil while none is.
  private func dropIndex() -> Int? {
    guard let editing, let lift = editing.gestures.lift, case let .pin(text) = lift.id, editing.isOverRow(lift.finger) else { return nil }
    return editing.rowIndex(at: lift.finger.x, without: text)
  }

  /// A place in the row for a pin: where one carried over it would go, and the row's look while it has none.
  private var slot: some View {
    VStack(spacing: 6) {
      DashedOutline(corner: Corner.large).frame(width: side, height: side)
      Text(" ").font(isLarge ? .subheadline.weight(.semibold) : .footnote.weight(.medium)).accessibilityHidden(true)
    }
    .frame(width: side + 4)
    .accessibilityHidden(true)
  }

  private func card(_ route: Route, _ face: PinFace, isFirst: Bool, isLast: Bool, isEditing: Bool) -> some View {
    let editable = !model.services.isReadOnly()
    let text = Pins.write([route]).first ?? ""
    let isLifted = lift?.pin == text, isOut = isLifted && lift?.isOut == true
    return VStack(spacing: 6) {
      Button { open(route) } label: {
        PhotoCover(thumbs, face.cover, color: face.color)
          .overlay { if face.cover == nil { Image(systemName: face.symbol).font(.title2).foregroundStyle(.secondary) } }
          .frame(width: side, height: side)
          .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
          .contentShape(.rect(cornerRadius: Corner.large))
      }
      .buttonStyle(PressStyle())
      // In edit mode a pin opens nothing: a hold lifts it.
      .allowsHitTesting(!isEditing)
      .contextMenu {
        if editable, !isEditing {
          if editing != nil {
            Button(tr(S.library_place_on_page), systemImage: "square.grid.2x2") { editing?.place(text) }
          }
          Button(tr(S.library_unpin), systemImage: "pin.slash") { unpin(route) }
          if let editing, editing.canEdit {
            Button(tr(S.library_edit_page), systemImage: "pencil") { withAnimation(policy.fade()) { editing.enter() } }
          }
        }
      }
      Text(face.label).font(isLarge ? .subheadline.weight(.semibold) : .footnote.weight(.medium)).lineLimit(1)
    }
    .frame(width: side + 4)
    .opacity(isLifted ? 0 : 1)
    .overlay(alignment: .top) { if isLifted, !isOut { DashedOutline(corner: Corner.large).frame(width: side, height: side) } }
    // Out of the row: no room taken, the row closes up behind it.
    .frame(width: isOut ? 0 : side + 4)
    .padding(.trailing, isOut ? -12 : 0)
    .accessibilityHidden(isOut)
    .modifier(RowFrame(isOn: editing != nil) { editing?.rowCards[text] = $0 })
    .contentShape(.rect)
    .gesture(HoldTracker(hold: Approved.Search.hold * 0.8, slop: Approved.Search.slop, isEnabled: isEditing && editable) { phase, at in
      carrying(text, phase, at)
    })
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(face.label)
    .accessibilityAddTraits(.isButton)
    .accessibilityAction { if !isEditing { open(route) } }
    .accessibilityActions {
      if editable {
        if !isFirst { Button(tr(S.library_move_earlier)) { step(route, -1) } }
        if !isLast { Button(tr(S.library_move_later)) { step(route, 1) } }
        if let editing {
          Button(tr(S.library_place_on_page)) { editing.place(text) }
        }
        Button(tr(S.library_unpin)) { unpin(route) }
      }
    }
    .accessibilityIdentifier("pin-\(PinsText.id(route))")
  }

  private func unpin(_ route: Route) {
    if let editing, let text = Pins.write([route]).first { editing.unpin(text) } else { model.unpin(route) }
  }

  private func step(_ route: Route, _ by: Int) {
    if let editing, let text = Pins.write([route]).first { editing.rowStep(text, by: by) } else { model.step(route, by) }
  }

  // MARK: Carrying a pin

  /// The lifted pin along the row, under the finger.
  @ViewBuilder private var copy: some View {
    if let lift, !lift.isOut, let route = Pins.read([lift.pin]).first, let face = model.face(route), let row = editing?.rowFrame {
      PhotoCover(thumbs, face.cover, color: face.color)
        .overlay { if face.cover == nil { Image(systemName: face.symbol).font(.title2).foregroundStyle(.secondary) } }
        .frame(width: side, height: side)
        .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
        .scaleEffect(Approved.Search.lift)
        .shadow(color: .black.opacity(0.25), radius: 10, y: 6)
        .offset(x: lift.card.minX - row.minX + lift.finger.x - lift.from.x, y: lift.card.minY - row.minY + lift.finger.y - lift.from.y)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
  }

  private func carrying(_ pin: String, _ phase: UIGestureRecognizer.State, _ at: CGPoint) {
    guard let editing else { return }
    let gestures = editing.gestures
    switch phase {
    case .began:
      guard !gestures.isBusy, let card = editing.rowCards[pin] else { return }
      Haptics.shared.play(.dragStart)
      lift = RowLift(pin: pin, from: at, card: card, finger: at, order: model.rowTexts)
    case .changed:
      guard var lift else { return }
      lift.finger = at
      if lift.isOut {
        gestures.moved(to: at)
      } else if !editing.isOverRow(at) {
        // Out of the row: the page's grid carries it on, as a tile, with the gap where it would land.
        lift.isOut = true
        lift.order = model.rowTexts
        let shown = editing.model.layout.isShown(editing.model.layoutContext)
        let drawn = editing.model.layout.grid.inPackedOrder(columns: editing.editor.columns, shown).drawn(shown)
        gestures.arrived(drawn, GridEntry(.pin(pin), .tile), at: at)
      } else {
        let index = editing.rowIndex(at: at.x, without: pin)
        var order = model.rowTexts.filter { $0 != pin }
        order.insert(pin, at: min(index, order.count))
        if order != lift.order { Haptics.shared.play(.fastTick) }
        lift.order = order
      }
      self.lift = lift
    case .ended:
      guard let lift else { return }
      self.lift = nil
      if lift.isOut {
        gestures.drop()
      } else {
        Haptics.shared.play(.end)
        if let to = lift.order.firstIndex(of: pin) { editing.moveInRow(pin, to: to) }
      }
    case .cancelled, .failed:
      if lift?.isOut == true { gestures.cancel() }
      lift = nil
    default: break
    }
  }

  private var add: some View {
    Button { adding = true } label: {
      RoundedRectangle(cornerRadius: Corner.large, style: .continuous)
        .strokeBorder(.secondary.opacity(0.7), style: StrokeStyle(lineWidth: 1.5, dash: [5, 5]))
        .frame(width: side, height: side)
        .overlay { Image(systemName: "plus").font(.title2.weight(.medium)).foregroundStyle(.secondary) }
        .contentShape(.rect(cornerRadius: Corner.large))
    }
    .buttonStyle(PressStyle())
    .accessibilityLabel(tr(S.library_pin_something))
    .accessibilityIdentifier("add-pin")
  }
}

/// A view's frame in the window, for the row's drops; nothing added where it is off.
private struct RowFrame: ViewModifier {
  let isOn: Bool
  let measured: (CGRect) -> Void

  func body(content: Content) -> some View {
    if isOn {
      content.onGeometryChange(for: CGRect.self, of: { $0.frame(in: .global) }) { measured($0) }
    } else {
      content
    }
  }
}

/// What may be pinned, by name, in sections (the Library's pages, albums, spaces, then the rest), with a search over the names.
struct PinSheet: View {
  let model: LibraryModel
  let thumbs: Thumbs
  let done: () -> Void
  @State private var query = ""
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 36

  var body: some View {
    let sections = model.candidates(matching: query)
    NavigationStack {
      List {
        ForEach(sections, id: \.0) { group, rows in
          Section(tr(group.title)) {
            ForEach(rows, id: \.0) { route, label in row(route, label) }
          }
        }
      }
      .overlay {
        if sections.isEmpty, !query.isEmpty { ContentUnavailableView.search(text: query) }
      }
      .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: tr(S.search))
      .autocorrectionDisabled()
      .pageColor()
      .navigationTitle(tr(S.library_pin_something))
      .inlineTitle()
      .toolbar { CancelButton(action: done) }
    }
    .presentationDetents([.medium, .large])
    .task { await model.services.readCandidates() }
  }

  /// Its cover where its page has one, else its symbol; the pin says what a tap does.
  private func row(_ route: Route, _ label: String) -> some View {
    let face = model.face(route)
    return Button {
      model.pin(route)
      done()
    } label: {
      HStack(spacing: 12) {
        PhotoCover(thumbs, face?.cover, color: face?.color ?? 0)
          .overlay {
            if face?.cover == nil {
              Rectangle().fill(.background.secondary)
                .overlay { Image(systemName: face?.symbol ?? "pin").font(.body).foregroundStyle(.secondary) }
            }
          }
          .frame(width: side, height: side)
          .clipShape(.rect(cornerRadius: Corner.small, style: .continuous))
          .accessibilityHidden(true)
        Text(label).foregroundStyle(Color.primary).lineLimit(1)
        Spacer(minLength: 8)
        Image(systemName: "pin").foregroundStyle(.tint).accessibilityHidden(true)
      }
    }
    .accessibilityLabel(label)
    .accessibilityIdentifier("candidate-\(PinsText.id(route))")
  }
}

/// A short stable name of a page, for tests and identifiers.
enum PinsText {
  static func id(_ route: Route) -> String { Pins.write([route]).first?.filter { $0.isLetter || $0.isNumber } ?? "" }
}

/// What a list page puts above its photos and in its bar: the trash's retention, emptying and restoring (Flutter's trash page).
public struct LibraryListChrome: ViewModifier {
  private let model: LibraryModel
  private let list: LibraryList
  @State private var asking: LibraryModel.TrashAction?
  @State private var working = false
  @Environment(\.strings) private var tr

  public init(_ model: LibraryModel, _ list: LibraryList) {
    self.model = model
    self.list = list
  }

  public func body(content: Content) -> some View {
    // The grid reaches into the safe area wherever it touches its edge; under a line of its own it starts below the bar, as
    // the partner page's does under its header.
    VStack(spacing: 0) {
      if list == .trash, let days = model.services.trashDays() {
        Text(tr(S.trash_page_info, ["days": .number(days)]))
          .font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
          .padding(.horizontal, 18).padding(.vertical, 6)
          .accessibilityIdentifier("trash-retention")
      } else {
        Color.clear.frame(height: 1).accessibilityHidden(true)
      }
      content
    }
    .navigationTitle(tr(LibraryModel.title(list)))
    .inlineTitle()
    .toolbar {
      if list == .trash, model.services.trash != nil, model.isOffered(.trash), !model.services.isReadOnly() {
        ToolbarItem(placement: .topBarTrailing) { menu }
      }
    }
    .confirmationDialog(title, isPresented: Binding { asking != nil } set: { if !$0 { asking = nil } }, titleVisibility: .visible) {
      if let action = asking {
        Button(title, role: action == .empty ? .destructive : nil) { perform(action) }
      }
    } message: {
      Text(asking == .empty ? tr(S.empty_trash_confirmation) : tr(S.assets_restore_confirmation))
    }
  }

  private var title: String { asking == .restoreAll ? tr(S.restore_all) : tr(S.empty_trash) }

  /// Disabled without the server, saying so; and while one runs.
  private var menu: some View {
    let offline = model.services.isOffline()
    let empty = (model.summary(.trash)?.count ?? 0) == 0
    return Menu {
      Button(tr(S.restore_all), systemImage: "arrow.uturn.backward") { asking = .restoreAll }.disabled(offline || empty || working)
      Button(tr(S.empty_trash), systemImage: "trash.slash", role: .destructive) { asking = .empty }.disabled(offline || empty || working)
      if offline { Text(tr(S.offline)) }
    } label: {
      Image(systemName: "ellipsis")
    }
    .accessibilityLabel(tr(S.more))
    .accessibilityIdentifier("trash-menu")
  }

  private func perform(_ action: LibraryModel.TrashAction) {
    working = true
    Task {
      await model.run(action)
      working = false
    }
  }
}

/// The photo library's albums, Recents first, each opening its photos.
public struct DeviceAlbumsPage: View {
  private let model: LibraryModel
  private let open: (Route) -> Void
  @Environment(\.strings) private var tr

  public init(_ model: LibraryModel, open: @escaping (Route) -> Void) {
    self.model = model
    self.open = open
  }

  public var body: some View {
    Group {
      if let albums = model.deviceAlbums {
        if albums.isEmpty {
          EmptyMessage("iphone", tr(S.on_this_device), tr(S.nothing_here_yet))
        } else {
          List(albums) { album in
            Button { open(.deviceAlbum(album.id)) } label: {
              HStack {
                Label(LibraryModel.name(album, tr), systemImage: album.kind == .library ? "photo.on.rectangle" : "rectangle.stack")
                Spacer()
                Text(album.count.formatted()).foregroundStyle(.secondary).monospacedDigit()
              }
            }
            .foregroundStyle(.primary)
            .accessibilityIdentifier("device-album-\(album.id)")
          }
          .pageColor()
        }
      } else {
        ProgressView()
      }
    }
    .navigationTitle(tr(S.on_this_device))
    .task { await model.run() }
  }
}
#endif
