#if canImport(UIKit)
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// The tags of one level with a cover and a count, by name. A tag with others under it opens the next level, whose first row is
/// all its photos; any other opens its photos. The shell's search field filters it, over every level below.
public struct TagsPage: View {
  private let model: TagsModel
  private let path: String?
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @Environment(\.strings) private var tr
  @Environment(ShellContext.self) private var shell: ShellContext?

  public init(_ model: TagsModel, path: String?, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.model = model
    self.path = path
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    content
      .navigationTitle(path.map { TagEntry($0, ids: []).name } ?? tr(S.tags))
      .navigationBarTitleDisplayMode(path == nil ? .large : .inline)
      .task { await model.run() }
  }

  @ViewBuilder private var content: some View {
    if model.list.isEmpty {
      switch model.state {
      case .loading: ProgressView().accessibilityLabel(tr(S.loading))
      case .failed:
        EmptyMessage(
          "exclamationmark.triangle", tr(S.failed_to_load_assets), tr(S.sharing_needs_server),
          action: (tr(S.retry), { Task { await model.refresh() } }))
      case .ready: EmptyMessage("tag", tr(S.filter_no_tags_available), "")
      }
    } else {
      let route = Route.tags(path: path), typed = shell?.typed(on: route) ?? ""
      let shown = model.list.matching(typed, under: path)
      List {
        if typed.isEmpty, let path, let tag = model.list[path] {
          TagRow(tag, title: tr(S.all_photos), model: model, thumbs: thumbs) { open(.tag(tag.value, ids: tag.ids)) }
            .listRowSeparator(.hidden, edges: .top)
        }
        ForEach(shown) { tag in
          TagRow(tag, under: typed.isEmpty ? nil : tag.parent, inside: model.list.level(tag.value).count, model: model, thumbs: thumbs) {
            open(model.route(tag))
          }
          .listRowSeparator(path == nil && tag.id == shown.first?.id ? .hidden : .automatic, edges: .top)
        }
      }
      .listStyle(.plain)
      .scrollDismissesKeyboard(.interactively)
      .refreshable { await model.refresh() }
      .listSearching(shell?.typed?.page == AnyHashable(route))
      .overlay { if shown.isEmpty, !typed.isEmpty { EmptyMessage("magnifyingglass", tr(S.no_results), "") } }
    }
  }
}

private struct TagRow: View {
  let tag: TagEntry
  let title: String
  let under: String?
  let inside: Int
  let model: TagsModel
  let thumbs: Thumbs
  let open: () -> Void
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 56

  init(
    _ tag: TagEntry, title: String? = nil, under: String? = nil, inside: Int = 0, model: TagsModel, thumbs: Thumbs,
    open: @escaping () -> Void
  ) {
    self.tag = tag
    self.title = title ?? tag.name
    self.under = under
    self.inside = inside
    self.model = model
    self.thumbs = thumbs
    self.open = open
  }

  var body: some View {
    Button(action: open) {
      HStack(spacing: 14) {
        TagCover(model: model, tag: tag, thumbs: thumbs).frame(width: side, height: side).clipShape(.rect(cornerRadius: Corner.small))
        VStack(alignment: .leading, spacing: 1) {
          Text(title).font(.body).foregroundStyle(.primary).multilineTextAlignment(.leading)
          // Found by a search, wherever it is.
          if let under { Text(under).font(.footnote).foregroundStyle(.secondary) }
          if !line.isEmpty { Text(line).font(.footnote).foregroundStyle(.secondary) }
        }
        Spacer(minLength: 0)
        if inside > 0 {
          Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
        }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("tag-row")
  }

  private var line: String {
    let photos = tag.count.map { tr(S.items_count, ["count": .number($0)]) }
    let tags = inside > 0 ? tr(S.cmdk_count_tags, ["count": .number(inside)]) : nil
    return [photos, tags].compactMap { $0 }.joined(separator: " • ")
  }
}

/// A photo of the tag; the tag's own sign where it has none on this phone.
private struct TagCover: View {
  let model: TagsModel
  let tag: TagEntry
  let thumbs: Thumbs

  var body: some View {
    if let cover = model.cover(tag) {
      PhotoCover(thumbs, cover, color: 0)
    } else {
      Rectangle().fill(.quaternary).overlay { Image(systemName: "tag").foregroundStyle(.secondary) }.accessibilityHidden(true)
    }
  }
}

/// One tag's photos: the host's grid, under the tag's name.
public struct TagPage<Photos: View>: View {
  private let path: String
  private let photos: Photos

  public init(_ path: String, @ViewBuilder photos: () -> Photos) {
    self.path = path
    self.photos = photos()
  }

  public var body: some View {
    // The grid reaches into the safe area wherever it touches its edge; under a line of its own it starts below the bar.
    VStack(spacing: 0) {
      Color.clear.frame(height: 1).accessibilityHidden(true)
      photos
    }
    .navigationTitle(TagEntry(path, ids: []).name)
    .inlineTitle()
  }
}

/// Collections' way to tags: those with the most photos. Nothing while tags are off or there are none.
public struct TagsShelf: View {
  private let model: TagsModel
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .footnote) private var side: CGFloat = 92

  public init(_ model: TagsModel, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.model = model
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      if model.hasSome {
        ShelfTitle(tr(S.tags)) { open(.tags()) }
        ScrollView(.horizontal, showsIndicators: false) {
          LazyHStack(alignment: .top, spacing: 10) {
            ForEach(model.list.top(12)) { tag in
              Button { open(model.route(tag)) } label: {
                VStack(alignment: .leading, spacing: 5) {
                  TagCover(model: model, tag: tag, thumbs: thumbs).frame(width: side, height: side)
                    .clipShape(.rect(cornerRadius: Corner.medium))
                  Text(tag.name).font(.footnote.weight(.medium)).foregroundStyle(.primary).lineLimit(1)
                }
                .frame(width: side)
              }
              .buttonStyle(.plain)
            }
          }
          .padding(.horizontal, 18)
        }
        .scrollClipDisabled()
      } else {
        // Something to hang the reading on: modifiers of what draws nothing reach no view.
        Color.clear.frame(height: 0).accessibilityHidden(true)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .task { await model.run() }
  }
}
#endif
