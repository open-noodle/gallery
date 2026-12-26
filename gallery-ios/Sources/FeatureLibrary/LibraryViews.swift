#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A cover with its name over it, darkened toward the bottom (the prototype's `Captioned`).
struct Captioned: View {
  let thumbs: Thumbs
  let cover: RowKey?
  let color: UInt32
  let title: String
  var sub: String?
  var symbol: String?

  var body: some View {
    let dark = captionShade(color == 0 ? 0x333333 : color)
    PhotoCover(thumbs, cover, color: color)
      .overlay {
        LinearGradient(
          stops: [.init(color: .clear, location: 0.2), .init(color: dark.opacity(0.62), location: 0.72), .init(color: dark.opacity(0.94), location: 1)],
          startPoint: .top, endPoint: .bottom)
      }
      .overlay(alignment: .bottomLeading) {
        HStack(spacing: 7) {
          if let symbol { Image(systemName: symbol).font(.footnote.weight(.semibold)) }
          VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(2).minimumScaleFactor(0.8)
            if let sub { Text(sub).font(.footnote.weight(.medium)).opacity(0.85).lineLimit(1) }
          }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14).padding(.bottom, 11)
      }
  }
}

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

/// The pinned row: what the user chose, and a place to pin more. A long press, or VoiceOver's actions, move a pin or
/// take it away. A pin whose page is gone is not shown and keeps its place.
public struct PinnedRow: View {
  private let model: LibraryModel
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @State private var adding = false
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 86

  public init(_ model: LibraryModel, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.model = model
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    let shown = model.shownPins
    let canPin = model.canPin && !model.services.isReadOnly()
    if !shown.isEmpty || canPin {
      VStack(alignment: .leading, spacing: 0) {
        ShelfTitle(tr(S.library_pinned))
        ScrollView(.horizontal, showsIndicators: false) {
          HStack(alignment: .top, spacing: 12) {
            ForEach(Array(shown.enumerated()), id: \.element.0) { index, pin in
              card(pin.0, pin.1, isFirst: index == 0, isLast: index == shown.count - 1)
            }
            if canPin { add }
          }
          .padding(.horizontal, 18)
        }
        .scrollClipDisabled()
      }
      .sheet(isPresented: $adding) { PinSheet(model: model, thumbs: thumbs) { adding = false } }
    }
  }

  private func card(_ route: Route, _ face: PinFace, isFirst: Bool, isLast: Bool) -> some View {
    let editable = !model.services.isReadOnly()
    return VStack(spacing: 6) {
      Button { open(route) } label: {
        PhotoCover(thumbs, face.cover, color: face.color)
          .overlay { if face.cover == nil { Image(systemName: face.symbol).font(.title2).foregroundStyle(.secondary) } }
          .frame(width: side, height: side)
          .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
          .contentShape(.rect(cornerRadius: Corner.large))
      }
      .buttonStyle(PressStyle())
      .contextMenu {
        if editable {
          if !isFirst { Button(tr(S.library_move_earlier), systemImage: "arrow.backward") { model.step(route, -1) } }
          if !isLast { Button(tr(S.library_move_later), systemImage: "arrow.forward") { model.step(route, 1) } }
          Button(tr(S.library_unpin), systemImage: "pin.slash") { model.unpin(route) }
        }
      }
      Text(face.label).font(.footnote.weight(.medium)).lineLimit(1)
    }
    .frame(width: side + 4)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(face.label)
    .accessibilityAddTraits(.isButton)
    .accessibilityAction { open(route) }
    .accessibilityActions {
      if editable {
        if !isFirst { Button(tr(S.library_move_earlier)) { model.step(route, -1) } }
        if !isLast { Button(tr(S.library_move_later)) { model.step(route, 1) } }
        Button(tr(S.library_unpin)) { model.unpin(route) }
      }
    }
    .accessibilityIdentifier("pin-\(PinsText.id(route))")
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
  @Environment(ShellContext.self) private var shell: ShellContext?

  public init(_ model: LibraryModel, open: @escaping (Route) -> Void) {
    self.model = model
    self.open = open
  }

  public var body: some View {
    Group {
      if let all = model.deviceAlbums {
        let albums = LibraryModel.matching(all, shell?.typed(on: Route.deviceAlbums) ?? "", tr)
        if all.isEmpty {
          switch model.deviceIndex.noAlbums {
          case .none: EmptyMessage("iphone", tr(S.on_this_device), tr(S.nothing_here_yet))
          case let .reading(seen, total):
            ReadingProgress(
              tr(S.backup_say_device_looking), seen: seen, total: total,
              count: "\(seen.formatted(.number.locale(tr.locale.locale))) / \(total.formatted(.number.locale(tr.locale.locale)))"
            )
            .padding(32)
          case .unreadable: EmptyMessage("exclamationmark.triangle", tr(S.backup_say_device_unread), "")
          }
        } else if albums.isEmpty {
          EmptyMessage("magnifyingglass", tr(S.no_albums_found), "")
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
