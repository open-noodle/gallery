import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Albums of this device: included in backup, excluded from it, or neither. `openAlbum` shows an album's photos.
public struct AlbumSelectionScreen: View {
  private let catalog: any DeviceCatalog
  private let openAlbum: (DeviceAlbum) -> Void
  @State private var model: AlbumSelectionModel
  @State private var isExplaining = false
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var size
  @Environment(\.accent) private var accent

  public init(_ catalog: any DeviceCatalog, _ model: AlbumSelectionModel, openAlbum: @escaping (DeviceAlbum) -> Void) {
    self.catalog = catalog
    self.openAlbum = openAlbum
    _model = State(initialValue: model)
  }

  public var body: some View {
    List {
      if model.access == .limited || !model.access.canRead { PhotoAccessSections(catalog: catalog, access: model.access) }
      if model.access.canRead { albums }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_album_selection_page_select_albums))
    .inlineTitle()
    .pageColor()
    .searchable(text: $model.query, prompt: tr(S.search_albums))
    .toolbar {
      ToolbarItem {
        Button(tr(S.info), systemImage: "info.circle") { isExplaining = true }.accessibilityIdentifier("info")
      }
    }
    .alert(tr(S.backup_album_selection_page_selection_info), isPresented: $isExplaining) {
      Button(tr(S.done)) {}
    } message: {
      Text(tr(S.backup_album_selection_page_assets_scatter))
    }
    .alert(message, isPresented: Binding { model.message != nil } set: { if !$0 { model.message = nil } }) {
      Button(tr(S.done)) {}
    }
    .task { await model.follow() }
  }

  private var message: String {
    switch model.message {
    case .recentsStay: tr(S.backup_album_recents_stay)
    case .notSaved, nil: tr(S.scaffold_body_error_occurred)
    }
  }

  @ViewBuilder private var albums: some View {
    if let albums = model.albums {
      Section {
        if !model.selected.isEmpty || !model.excluded.isEmpty { chips }
        if size.isAccessibilitySize { all } else { HStack { all } }
      } header: {
        Text(tr(S.albums_on_device_count, ["count": .number(albums.count)])).textCase(nil)
      } footer: {
        Text(tr(S.backup_album_selection_page_albums_tap))
      }
      Section {
        if model.shown.isEmpty { Text(tr(model.query.isEmpty ? S.no_albums_found : S.album_search_not_found)) }
        ForEach(model.shown) { album in AlbumRow(album: album, model: model, openAlbum: openAlbum) }
      }
    } else if model.hasFailed {
      Section { Notice(tr(S.scaffold_body_error_occurred), .problem) }
    } else {
      Section { ProgressView().frame(maxWidth: .infinity) }
    }
  }

  @ViewBuilder private var all: some View {
    Button(tr(S.select_all), systemImage: "checkmark.circle.fill", action: model.selectAll)
      // Two in one row: without it the row is one button that does both.
      .buttonStyle(.borderless)
      .foregroundStyle(model.canSelectAll ? accent.color : .secondary)
      .disabled(!model.canSelectAll)
      .accessibilityIdentifier("select-all")
    if !size.isAccessibilitySize { Spacer(minLength: 0) }
    Button(tr(S.deselect_all), systemImage: "circle", action: model.deselectAll)
      .buttonStyle(.borderless)
      .foregroundStyle(model.canDeselectAll ? accent.color : .secondary)
      .disabled(!model.canDeselectAll)
      .accessibilityIdentifier("deselect-all")
  }

  private var chips: some View {
    FlowLayout(spacing: 8) {
      ForEach(model.selected) { Chip(album: $0, isExcluded: false, remove: model.remove) }
      ForEach(model.excluded) { Chip(album: $0, isExcluded: true, remove: model.remove) }
    }
    .padding(.vertical, 4)
  }
}

private struct Chip: View {
  let album: DeviceAlbum
  let isExcluded: Bool
  let remove: (DeviceAlbum) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    Button { remove(album) } label: {
      HStack(spacing: 6) {
        Text(album.name).lineLimit(1)
        Image(systemName: "xmark.circle.fill").accessibilityHidden(true)
      }
      .font(.footnote.weight(.semibold))
      .padding(.horizontal, 10)
      .padding(.vertical, 7)
      .foregroundStyle(.white)
      .background(isExcluded ? Color.red : accent.color, in: .capsule)
    }
    .buttonStyle(.plain)
    .accessibilityLabel(album.name)
    .accessibilityValue(tr(isExcluded ? S.backup_album_excluded : S.selected))
    .accessibilityHint(tr(S.remove))
  }
}

private struct AlbumRow: View {
  let album: DeviceAlbum
  let model: AlbumSelectionModel
  let openAlbum: (DeviceAlbum) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    HStack(spacing: 12) {
      HStack(spacing: 12) {
        icon.font(.title3).accessibilityHidden(true)
        VStack(alignment: .leading, spacing: 2) {
          Text(album.name)
          Text(count).font(.footnote).foregroundStyle(.secondary)
        }
        Spacer(minLength: 0)
      }
      .contentShape(.rect)
      .gesture(taps)
      .accessibilityElement(children: .combine)
      .accessibilityAddTraits(album.selection == .selected ? [.isButton, .isSelected] : .isButton)
      .accessibilityValue(album.selection == .excluded ? tr(S.backup_album_excluded) : "")
      .accessibilityAction { model.toggle(album) }
      .accessibilityAction(named: excludeTitle) { model.toggleExcluded(album) }
      .accessibilityIdentifier("album-\(album.name)")
      Button(tr(S.import_view_photos), systemImage: "photo") { openAlbum(album) }
        .labelStyle(.iconOnly)
        .buttonStyle(.borderless)
        .frame(minWidth: 44, minHeight: 44)
    }
    .swipeActions {
      Button(excludeTitle, systemImage: "minus.circle") { model.toggleExcluded(album) }.tint(.red)
    }
    .contextMenu {
      Button(album.selection == .selected ? tr(S.remove) : tr(S.backup_album_include), systemImage: "checkmark.circle") { model.toggle(album) }
      Button(excludeTitle, systemImage: "minus.circle") { model.toggleExcluded(album) }
      Button(tr(S.import_view_photos), systemImage: "photo") { openAlbum(album) }
    }
  }

  private var taps: some Gesture {
    let twice = TapGesture(count: 2).onEnded {
      play()
      model.toggleExcluded(album)
    }
    return twice.exclusively(before: TapGesture().onEnded {
      play()
      model.toggle(album)
    })
  }

  private func play() {
    #if canImport(UIKit)
      Haptics.shared.play(.toggle)
    #endif
  }

  private var excludeTitle: String { tr(album.selection == .excluded ? S.remove : S.backup_album_exclude) }

  private var count: String {
    album.kind == .shared ? tr(S.backup_album_shared_count, ["count": .number(album.count)]) : album.count.formatted(.number.locale(tr.locale.locale))
  }

  private var icon: some View {
    switch album.selection {
    case .selected: Image(systemName: "checkmark.circle.fill").foregroundStyle(accent.color)
    case .excluded: Image(systemName: "minus.circle.fill").foregroundStyle(Color.red)
    case .none: Image(systemName: "circle").foregroundStyle(Color.secondary)
    }
  }
}

/// One after the other, in as many lines as it takes.
struct FlowLayout: Layout {
  let spacing: CGFloat

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache _: inout ()) -> CGSize {
    let places = places(proposal.width ?? .infinity, subviews)
    return CGSize(width: places.map(\.maxX).max() ?? 0, height: places.map(\.maxY).max() ?? 0)
  }

  func placeSubviews(in bounds: CGRect, proposal _: ProposedViewSize, subviews: Subviews, cache _: inout ()) {
    for (view, place) in zip(subviews, places(bounds.width, subviews)) {
      view.place(at: CGPoint(x: bounds.minX + place.minX, y: bounds.minY + place.minY), proposal: ProposedViewSize(place.size))
    }
  }

  private func places(_ width: CGFloat, _ subviews: Subviews) -> [CGRect] {
    var at = CGPoint.zero, line: CGFloat = 0
    return subviews.map { view in
      let wanted = view.sizeThatFits(.unspecified)
      let size = CGSize(width: min(wanted.width, width), height: wanted.height)
      if at.x > 0, at.x + size.width > width {
        at = CGPoint(x: 0, y: at.y + line + spacing)
        line = 0
      }
      defer { at.x += size.width + spacing }
      line = max(line, size.height)
      return CGRect(origin: at, size: size)
    }
  }
}
