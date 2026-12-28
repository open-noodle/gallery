#if canImport(UIKit)
import CoreModel
import CoreREST
import GalleryStrings
import SwiftUI
import UIDesign

/// A folder's page: the way to it, its folders, then its photos, as Flutter's `FolderPage` lists them. There is no
/// selection: a tap opens a folder or the viewer, and nothing else is offered on a row.
public struct FolderPage: View {
  @State private var model: FolderPageModel
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale
  @Environment(ShellContext.self) private var shell: ShellContext?

  public init(_ browser: FolderBrowser, path: String) {
    _model = State(initialValue: FolderPageModel(browser, path: path))
  }

  public var body: some View {
    List {
      if model.path != FolderTree.top {
        Section { FolderCrumbs(model) }.listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
      }
      if case let .ready(folders, photos) = model.content {
        if !folders.isEmpty {
          Section { ForEach(folders) { FolderRow(entry: $0) } }
        }
        photoSection(photos)
      }
    }
    .pageColor()
    .overlay { message }
    .refreshable { await model.reload() }
    .navigationTitle(model.name ?? tr(S.folders))
    .navigationBarTitleDisplayMode(model.name == nil ? .large : .inline)
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button { model.flipOrder() } label: { Label(tr(S.change_display_order), systemImage: "arrow.up.arrow.down") }
          .accessibilityIdentifier("folder-order")
          .disabled(!model.browser.isOnline)
      }
    }
    .task { await model.run() }
    .onChange(of: shell?.typed(on: Route.folder(model.path)) ?? "", initial: true) { model.search = $1 }
  }

  @ViewBuilder private func photoSection(_ photos: FolderPageModel.Photos) -> some View {
    switch photos {
    case .loading: Section { ProgressView().frame(maxWidth: .infinity).accessibilityLabel(tr(S.loading)) }
    case let .failed(isAway):
      Section {
        VStack(alignment: .leading, spacing: 8) {
          Text(tr(S.failed_to_load_assets)).font(.headline)
          if isAway { Text(tr(S.sharing_needs_server)).foregroundStyle(.secondary) }
          Button(tr(S.retry)) { model.retry() }.button(.secondary).accessibilityIdentifier("folder-photos-retry")
        }
      }
    case let .ready(list):
      if !list.isEmpty {
        Section { ForEach(list, id: \.id) { photo in PhotoRow(model: model, photo: photo, locale: locale) } }
      }
    }
  }

  @ViewBuilder private var message: some View {
    switch model.content {
    case .offline: EmptyMessage("wifi.slash", tr(S.offline), tr(S.sharing_needs_server))
    case .loading: ProgressView().accessibilityLabel(tr(S.loading))
    case let .failed(isAway):
      EmptyMessage(
        "exclamationmark.triangle", tr(S.failed_to_load_folder), isAway ? tr(S.sharing_needs_server) : "",
        action: (tr(S.retry), { model.retry() })
      )
    case .notFound: EmptyMessage("questionmark.folder", tr(S.folder_not_found), "")
    case .empty: EmptyMessage("folder", tr(S.empty_folder), "")
    case .noMatch: EmptyMessage("magnifyingglass", tr(S.no_results), "")
    case .ready: EmptyView()
    }
  }
}

/// The way from the top: each step goes back to its folder; what does not fit folds into a menu in the middle, and a name
/// that is still too long loses its middle, so that both its start and its end show.
struct FolderCrumbs: View {
  let model: FolderPageModel
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  init(_ model: FolderPageModel) { self.model = model }

  var body: some View {
    let crumbs = model.crumbs
    ViewThatFits(in: .horizontal) {
      ForEach(Self.rooms(crumbs.count), id: \.self) { room in
        line(CrumbFold.fold(crumbs, room: room))
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.path))
    .accessibilityIdentifier("folder-crumbs")
  }

  /// From everything down to the fewest places a fold leaves.
  static func rooms(_ count: Int) -> [Int] { [count] + [6, 5, 4, 3].filter { $0 < count } }

  private func line(_ steps: [CrumbFold.Step]) -> some View {
    HStack(spacing: 4) {
      ForEach(Array(steps.enumerated()), id: \.offset) { at, step in
        if at > 0 { Image(systemName: "chevron.forward").font(.caption2).foregroundStyle(.secondary).accessibilityHidden(true) }
        switch step {
        case let .crumb(crumb):
          let isLast = at == steps.count - 1
          Button { model.goTo(crumb) } label: {
            Text(crumb.name ?? tr(S.folders)).lineLimit(1).truncationMode(.middle)
              .fontWeight(isLast ? .semibold : .regular)
          }
          .buttonStyle(.borderless)
          .foregroundStyle(isLast ? Color.primary : accent.color)
          .disabled(isLast)
          .layoutPriority(isLast ? 1 : 0)
          .accessibilityAddTraits(isLast ? .isHeader : [])
        case let .folded(hidden):
          Menu {
            ForEach(hidden, id: \.path) { crumb in Button(crumb.name ?? tr(S.folders)) { model.goTo(crumb) } }
          } label: {
            Image(systemName: "ellipsis").frame(minWidth: 24, minHeight: 24)
          }
          .accessibilityLabel(tr(S.path))
          .accessibilityIdentifier("folder-crumbs-more")
        }
      }
    }
    .font(.subheadline)
    .fixedSize(horizontal: false, vertical: true)
  }
}

/// A folder under this one.
private struct FolderRow: View {
  let entry: FolderEntry
  @Environment(\.strings) private var tr

  var body: some View {
    NavigationLink(value: Route.folder(entry.path)) {
      HStack(spacing: 12) {
        Image(systemName: "folder.fill").font(.title).foregroundStyle(.tint).accessibilityHidden(true)
        VStack(alignment: .leading, spacing: 2) {
          Text(entry.name).font(.body.weight(.semibold)).lineLimit(2).truncationMode(.middle)
          if entry.folders > 0 {
            Text(tr(S.folder_subfolders_count, ["count": .number(entry.folders)])).font(.subheadline).foregroundStyle(.secondary)
          }
        }
      }
    }
    .accessibilityIdentifier("folder-row")
  }
}

/// A photo of this folder, with its file's name, size and date as Flutter shows them.
private struct PhotoRow: View {
  let model: FolderPageModel
  let photo: FolderPhoto
  let locale: Locale
  @Environment(\.displayScale) private var scale
  @Environment(\.strings) private var tr
  @State private var image: CGImage?
  private static let side: CGFloat = 64

  var body: some View {
    Button { model.open(photo) } label: {
      HStack(spacing: 12) {
        thumbnail
        VStack(alignment: .leading, spacing: 2) {
          Text(photo.name).font(.body.weight(.semibold)).lineLimit(2).truncationMode(.middle).foregroundStyle(.primary)
          Text(line).font(.subheadline).foregroundStyle(.secondary)
        }
        Spacer(minLength: 0)
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isButton)
    .accessibilityValue(photo.isVideo ? tr(S.video) : "")
    .accessibilityIdentifier("folder-photo")
    .task(id: photo.id) { image = await model.browser.picture(photo.id, side: Int(Self.side * scale)) }
  }

  private var thumbnail: some View {
    ZStack {
      RoundedRectangle(cornerRadius: Corner.medium).fill(Color.secondary.opacity(0.15))
      if let image {
        Image(decorative: image, scale: scale).resizable().scaledToFill()
      }
      if photo.isVideo {
        Image(systemName: "play.fill").font(.caption).foregroundStyle(.white).shadow(radius: 2)
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing).padding(6)
      }
    }
    .frame(width: Self.side, height: Self.side)
    .clipShape(RoundedRectangle(cornerRadius: Corner.medium))
    .accessibilityHidden(true)
  }

  private var line: String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.locale = locale
    let date = Date(timeIntervalSince1970: Double(photo.createdAt) / 1000)
      .formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: calendar))
    guard let size = photo.fileSize else { return date }
    return size.formatted(.byteCount(style: .file).locale(locale)) + " • " + date
  }
}
#endif
