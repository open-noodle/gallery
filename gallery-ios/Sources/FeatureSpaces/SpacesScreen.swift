#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// The list of spaces, as a place of the bar or a page of the Library. Its bar's items are the shell's to add.
public struct SpacesScreen: View {
  private let spaces: SpacesFeature
  private let open: (RemoteId) -> Void
  @State private var creating = false
  @State private var editing: Space?
  @State private var deleting: Space?
  @State private var made: RemoteId?
  @State private var width: CGFloat = 0
  @AppStorage("spaces.density") private var density = CardDensity.large
  @Namespace private var zoom
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  /// `open` shows a space's page: a new one's too.
  public init(_ spaces: SpacesFeature, open: @escaping (RemoteId) -> Void) {
    self.spaces = spaces
    self.open = open
  }

  public var body: some View {
    let model = spaces.list
    ScrollView {
      // While searching, a filter row on the pattern of the Albums list's.
      if model.isSearching, !model.all.isEmpty {
        FilterRow(tr(S.filter), selection: Binding { model.filter } set: { model.filter = $0 }, values: SpaceFilter.allCases,
                  identifier: "space-filter") { tr($0.label) }
          .padding(.horizontal, 18).padding(.vertical, 4)
      }
      switch model.content {
      case .loading: SpacesWaiting()
      case .spaces: grid(model)
      case .failed, .empty: EmptySpacesView(model: model) { creating = true }.padding(.top, 40)
      }
    }
    .scrollDismissesKeyboard(.interactively)
    .scrollsUnderHeader()
    .listSearching(model.isSearching)
    .pinchesCards($density, id: RemoteId.self)
    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    .pageColor()
    .navigationTitle(tr(S.spaces))
    // Search is the shell's field at the bottom, which drives the model's query.
    .refreshable { await model.refresh() }
    .toolbar { items(model) }
    .sheet(isPresented: $creating, onDismiss: showMade) { CreateSpaceScreen(spaces) { made = $0 } }
    .sheet(item: $editing) { space in
      EditSpaceScreen(EditSpaceModel(space) { await spaces.ports.spaces.start(.edit(space.id, $0)).value.error }) {
        shell.say(tr(S.spaces_edit_success))
      }
    }
    .confirmsDeleting($deleting) { delete($0, model) }
    .onAppear { ZoomOrigin.space = zoom }
    // Server lists are not reactive: every visit asks again (`gallery_bottom_nav.widget.dart`).
    .task { await model.refresh() }
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  @ToolbarContentBuilder private func items(_ model: SpacesModel) -> some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) { SortMenu(model: model, density: $density) }
    if model.canCreate != .hidden {
      ToolbarItem(placement: .topBarTrailing) {
        Button(tr(S.spaces_create), systemImage: "plus") { creating = true }
          .disabled(model.canCreate == .offline)
          .accessibilityHint(model.canCreate == .offline ? tr(S.sharing_changes_need_server) : "")
          .accessibilityIdentifier("create-space")
      }
    }
  }

  private func grid(_ model: SpacesModel) -> some View {
    VStack(alignment: .leading, spacing: 10) {
      Text(count(model)).font(.footnote).foregroundStyle(.secondary).padding(.horizontal, 20).accessibilityIdentifier("spaces-count")
      let gap: CGFloat = density == .small ? 10 : density == .medium ? 12 : 14
      LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: gap, alignment: .top), count: columns), spacing: gap) {
        ForEach(model.shown) { space in
          let actions = model.cardActions(space)
          SpaceCard(spaces: spaces, space: space, news: model.news(space, tr), zoom: zoom, density: density) { open(space.id) }
            .modifier(CardMenu(hasActions: !actions.isEmpty) { menu(space, actions, model) })
            .pinchableCard(space.id)
        }
      }
      .padding(.horizontal, 16)
    }
    .padding(.vertical, 8)
  }

  /// As many large cards as fit 320 points each, which is one on a phone; each smaller size one more.
  private var columns: Int {
    let large = max(1, Int((width - 32 + 14) / (320 + 14)))
    switch density {
    case .large: return large
    case .medium: return large + 1
    case .small: return large + 2
    }
  }

  private func count(_ model: SpacesModel) -> String {
    let line = model.countLine
    guard let total = line.total else { return tr(S.spaces_result_count, ["count": .number(line.shown)]) }
    // A member or the filter row narrows it without text: how many of all, with no empty quotes.
    if line.query.isEmpty { return tr(S.spaces_page_filtered_count, ["count": .number(line.shown), "total": .number(total)]) }
    return tr(S.spaces_page_search_result_count, ["count": .number(line.shown), "total": .number(total), "query": .text(line.query)])
  }

  /// A viewer gets none (`spaces.page.dart`).
  @ViewBuilder private func menu(_ space: Space, _ actions: [SpaceOperation], _ model: SpacesModel) -> some View {
    ForEach(actions, id: \.self) { operation in
      let isOffline = model.access(operation, space) == .offline
      switch operation {
      case .edit: Button(tr(S.spaces_edit), systemImage: "pencil") { editing = space }.disabled(isOffline)
      case .delete: Button(tr(S.spaces_delete), systemImage: "trash", role: .destructive) { deleting = space }.disabled(isOffline)
      default: EmptyView()
      }
    }
  }

  private func delete(_ space: Space, _ model: SpacesModel) {
    Task {
      let done = await model.delete(space)
      if !done { Haptics.shared.play(.reject) }
      shell.say(tr(done ? S.spaces_deleted : S.spaces_delete_failed))
    }
  }

  /// After the form has gone, or the page would open under it.
  private func showMade() {
    if let made { open(made) }
    made = nil
  }
}

/// The long press and VoiceOver's actions, only where there is something in them.
private struct CardMenu<Items: View>: ViewModifier {
  let hasActions: Bool
  @ViewBuilder let items: () -> Items

  func body(content: Content) -> some View {
    if hasActions { content.contextMenu { items() }.accessibilityActions { items() } } else { content }
  }
}

extension View {
  func confirmsDeleting(_ space: Binding<Space?>, _ delete: @escaping (Space) -> Void) -> some View {
    modifier(ConfirmDeleting(space: space, delete: delete))
  }
}

private struct ConfirmDeleting: ViewModifier {
  @Binding var space: Space?
  let delete: (Space) -> Void
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    content.confirmationDialog(
      tr(S.spaces_delete), isPresented: Binding { space != nil } set: { if !$0 { space = nil } }, titleVisibility: .visible,
      presenting: space
    ) { space in
      Button(tr(S.delete), role: .destructive) { delete(space) }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { space in
      Text(tr(S.spaces_delete_confirmation, ["name": .text(space.name)]))
    }
  }
}

private struct SortMenu: View {
  let model: SpacesModel
  @Binding var density: CardDensity
  @Environment(\.strings) private var tr

  var body: some View {
    Menu {
      // What a pinch does, for whoever cannot pinch.
      CardDensityPicker($density)
      ForEach(SpaceSortMode.allCases, id: \.self) { mode in
        // The one that is chosen says which way; tapped again, it turns around.
        Button {
          model.choose(mode)
        } label: {
          if mode == model.sort {
            Label(tr(mode.title), systemImage: mode.order(reverse: model.reverse) == .asc ? "arrow.up" : "arrow.down")
          } else {
            Text(tr(mode.title))
          }
        }
        .accessibilityAddTraits(mode == model.sort ? .isSelected : [])
      }
    } label: {
      Label(tr(S.sort_by_label, ["label": .text(tr(model.sort.title))]), systemImage: "line.3.horizontal.decrease")
    }
    .accessibilityIdentifier("space-sort")
  }
}

/// What takes a moment shows nothing first, rather than two things.
private struct SpacesWaiting: View {
  @State private var isLate = false

  var body: some View {
    ProgressView()
      .opacity(isLate ? 1 : 0)
      .frame(maxWidth: .infinity)
      .padding(.top, 80)
      .task {
        try? await Task.sleep(for: .seconds(Motion.slow))
        isLate = !Task.isCancelled
      }
  }
}

private struct EmptySpacesView: View {
  let model: SpacesModel
  let create: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    switch model.content {
    case .failed:
      EmptyMessage("exclamationmark.triangle", tr(S.failed_to_load_spaces), tr(S.timeline_failed_subtitle)).accessibilityIdentifier("empty-failed")
    case let .empty(why):
      Group {
        switch why {
        case .arriving: EmptyMessage("rectangle.stack", tr(S.timeline_arriving_title), "")
        case .unreachable: EmptyMessage("icloud.slash", tr(S.timeline_unreachable_title), "")
        case .none:
          EmptyMessage(
            "person.2", tr(S.spaces_empty_title), tr(S.spaces_empty_subtitle), action: model.canCreate == .allowed ? (tr(S.spaces_create), create) : nil
          )
        case .noMatch:
          // Only a member or the filter row set, nothing typed: no text to quote.
          let query = model.query.trimmed
          EmptyMessage(
            "magnifyingglass", query.isEmpty ? tr(S.search_mode_no_matches) : tr(S.spaces_no_match, ["query": .text(query)]), "",
            action: (tr(S.clear), { model.clearSearch() }))
        }
      }
      .accessibilityIdentifier("empty-\(why)")
    case .loading, .spaces: EmptyView()
    }
  }
}

/// The prototype's card: its photo, its color and name, what is new, who is in it. The page grows out of it.
struct SpaceCard: View {
  let spaces: SpacesFeature
  let space: Space
  let news: String?
  let zoom: Namespace.ID?
  var density = CardDensity.large
  /// As tall as it is given, not its density's height: a card of a Collections widget (#1425).
  var fills = false
  let open: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    let corner = density == .small ? Corner.medium : Corner.large
    Button {
      if !Fingers.several { open() }
    } label: {
      SpaceBackdrop(thumbs: spaces.pictures.thumbs, space: space, small: density != .large)
        .overlay(alignment: .bottom) {
          switch density {
          case .large: words
          case .medium: fewerWords
          case .small: name
          }
        }
        .frame(minHeight: density == .large && !fills ? 208 : nil)
        .frame(height: fills ? nil : density == .medium ? 190 : density == .small ? 128 : nil)
        .frame(maxHeight: fills ? .infinity : nil)
        .clipShape(.rect(cornerRadius: corner, style: .continuous))
        .zoomSource(space.id, in: zoom, radius: corner)
        .contentShape(.rect(cornerRadius: corner))
    }
    .buttonStyle(PressStyle())
    // The button is the one element, what is new folded into its words: wrapped in another, the card was there twice, and the
    // new dot's identifier stood on the second.
    .accessibilityLabel([space.name, news, spaces.line(space)].compactMap { $0 }.joined(separator: ", "))
    .accessibilityIdentifier("space")
  }

  private var words: some View {
    HStack(alignment: .bottom) {
      VStack(alignment: .leading, spacing: 1) {
        HStack(spacing: 8) {
          Circle().fill(Color(rgb: (space.color ?? .primary).light)).frame(width: 10, height: 10)
            .overlay { Circle().strokeBorder(.white, lineWidth: 1.5).padding(-1.5) }
          Text(space.name).font(.title3.weight(.bold)).lineLimit(2).multilineTextAlignment(.leading)
          if news != nil { Circle().fill(.tint).frame(width: 9, height: 9).accessibilityHidden(true) }
        }
        if let news { Text(news).font(.subheadline.weight(.semibold)).lineLimit(1) }
        Text(tr(S.memory_assets_count, ["count": .number(space.photos)])).font(.subheadline.weight(.medium)).opacity(0.85)
      }
      Spacer(minLength: 8)
      MemberCircles(space.members.map { spaces.person($0.user) })
    }
    .foregroundStyle(.white)
    .padding(16)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
  }

  private var newDot: some View { Circle().fill(.tint).frame(width: 8, height: 8).accessibilityHidden(true) }

  /// Two to a row: its name and how many photos; who is in it is said, not drawn.
  private var fewerWords: some View {
    VStack(alignment: .leading, spacing: 1) {
      HStack(alignment: .firstTextBaseline, spacing: 6) {
        Text(space.name).font(.headline.weight(.bold)).lineLimit(2).multilineTextAlignment(.leading)
        if news != nil { newDot }
      }
      Text(tr(S.memory_assets_count, ["count": .number(space.photos)])).font(.footnote.weight(.medium)).opacity(0.85).lineLimit(1)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .foregroundStyle(.white)
    .padding(12)
    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
  }

  /// Three to a row: its name only, on one line.
  private var name: some View {
    HStack(spacing: 4) {
      Text(space.name).font(.footnote.weight(.semibold)).lineLimit(1)
      if news != nil { newDot }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .foregroundStyle(.white)
    .padding(.horizontal, 10)
    .padding(.bottom, 9)
    .dynamicTypeSize(...DynamicTypeSize.xxLarge)
  }
}

/// A space's photo with a shade for its words, or, without one, its color (`space_collage.dart`).
struct SpaceBackdrop: View {
  let thumbs: Thumbs
  let space: Space
  /// A card of two or three to a row: a smaller sign where there is no photo.
  var small = false

  var body: some View {
    let color = space.color ?? .primary
    if space.cover != nil {
      PhotoCover(thumbs, space.cover, color: space.coverColor, .large)
        .overlay {
          let dark = captionShade(space.coverColor)
          LinearGradient(
            stops: [.init(color: .clear, location: 0.25), .init(color: dark.opacity(0.62), location: 0.7), .init(color: dark.opacity(0.95), location: 1)],
            startPoint: .top, endPoint: .bottom
          )
        }
    } else {
      LinearGradient(colors: [Color(rgb: color.light), Color(rgb: color.dark)], startPoint: .topLeading, endPoint: .bottomTrailing)
        .overlay {
          Image(systemName: "person.2").font(.system(size: small ? 28 : 44, weight: .medium)).foregroundStyle(.white.opacity(0.7))
            .symbolSays(space.name)
            .padding(.bottom, small ? 24 : 40)
        }
        .accessibilityHidden(true)
    }
  }
}

extension SpaceColor {
  /// The two ends of a space's card where it has no photo (`spaceGradientColors`).
  var light: UInt32 {
    switch self {
    case .primary: 0x6366F1
    case .pink: 0xF9A8D4
    case .red: 0xF87171
    case .yellow: 0xFDE047
    case .blue: 0x60A5FA
    case .green: 0x4ADE80
    case .purple: 0xC084FC
    case .orange: 0xFB923C
    case .gray: 0x9CA3AF
    case .amber: 0xFBBF24
    }
  }

  var dark: UInt32 {
    switch self {
    case .primary: 0x4338CA
    case .pink: 0xEC4899
    case .red: 0xDC2626
    case .yellow: 0xEAB308
    case .blue: 0x2563EB
    case .green: 0x15803D
    case .purple: 0x7E22CE
    case .orange: 0xEA580C
    case .gray: 0x4B5563
    case .amber: 0xD97706
    }
  }

  var label: StringKey {
    switch self {
    case .primary: S.primary
    case .pink: S.primary_color_pink
    case .red: S.primary_color_red
    case .yellow: S.primary_color_yellow
    case .blue: S.space_color_blue
    case .green: S.primary_color_green
    case .purple: S.space_color_purple
    case .orange: S.primary_color_orange
    case .gray: S.space_color_gray
    case .amber: S.space_color_amber
    }
  }
}
#endif
