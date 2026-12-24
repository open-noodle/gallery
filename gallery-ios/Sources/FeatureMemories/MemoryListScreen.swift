#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// Every memory there is, or the saved ones.
public struct MemoryListScreen: View {
  private let model: MemoriesModel
  @State private var list: MemoryListModel
  @State private var recaps: RecapShelfModel?
  @State private var openRecap: OpenRecap?
  @State private var cards = MemoryCards()
  @State private var scroll = ScrollPosition(idType: RemoteId.self)
  @Environment(ShellContext.self) private var shell: ShellContext?
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  public init(_ model: MemoriesModel) {
    self.model = model
    _list = State(initialValue: MemoryListModel(model.ports.memories))
    _recaps = State(initialValue: model.ports.recaps.map { RecapShelfModel($0.recaps) })
  }

  public var body: some View {
    content
      .navigationTitle(tr(S.memories))
      .toolbar {
        // An item without anything in it would be an empty piece of glass.
        if shell?.isOffline == true { ToolbarItem(placement: .topBarTrailing) { OfflineMark(isShort: true) } }
        ToolbarItem(placement: .topBarTrailing) {
          Toggle(isOn: Binding { list.isSaved } set: { on in Task { await list.showSaved(on) } }) {
            Label(tr(S.memories_show_saved), systemImage: list.isSaved ? "heart.fill" : "heart")
          }
          .toggleStyle(.button)
          .accessibilityIdentifier("memories-saved")
        }
      }
      .task { await list.load() }
      .task { await recaps?.load() }
      // As after a return in the Flutter app.
      .onChange(of: phase) { if phase == .active { Task { await list.load() } } }
      .fullScreenCover(item: $openRecap) { open in
        if let ports = model.ports.recaps {
          RecapScreen(ports, year: open.year, strings: model.ports.strings, pictures: model.ports.pictures).statusBarHidden()
        }
      }
  }

  /// Above all memories, and not above the saved ones or what a search finds, which are a choice of them.
  @ViewBuilder private var shelf: some View {
    if let recaps, !list.isSaved, typed.isEmpty {
      RecapShelf(list: recaps.list, words: RecapWords(model.ports.strings, year: nil), pictures: model.ports.pictures) { openRecap = OpenRecap(year: $0) }
    }
  }

  @ViewBuilder private var content: some View {
    switch list.content {
    case .loading: MemorySkeleton()
    case .empty:
      VStack(spacing: 0) {
        shelf
        EmptyMessage("sparkles", tr(list.isSaved ? S.memories_saved_empty : S.memories_empty), "").accessibilityIdentifier("memories-empty")
          .frame(maxHeight: .infinity)
      }
    case .failed:
      EmptyMessage(
        "icloud.slash", tr(S.timeline_unreachable_title), tr(S.memories_offline_own), action: (tr(S.retry), { Task { await list.load() } })
      )
      .accessibilityIdentifier("memories-failed")
    case .memories: grid
    }
  }

  private var typed: String { shell?.typed(on: Route.memories) ?? "" }

  /// Those whose title matches what is typed, in the list's order.
  private var shown: [Memory] { ListMatch.kept(list.memories, typed) { [model.words.listTitle($0)] } }

  private var grid: some View {
    let shown = shown
    return ScrollView {
      shelf
      if list.isLocal {
        Text(tr(S.memories_offline_own)).font(.subheadline).foregroundStyle(.secondary)
          .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 16).padding(.top, 8)
          .accessibilityIdentifier("memories-local")
      }
      LazyVGrid(columns: MemoryCardView.columns, spacing: 12) {
        ForEach(Array(shown.enumerated()), id: \.element.id) { index, memory in
          MemoryCardView(model, memory, cards) { model.open(shown, at: index, from: cards) }
            .onAppear { if index >= shown.count - 12 { Task { await list.more() } } }
        }
      }
      .scrollTargetLayout()
      .padding(16)
      if list.isLoadingMore { ProgressView().padding() } else if shown.isEmpty { EmptyMessage("magnifyingglass", tr(S.no_results), "") }
      if list.moreFailed {
        Button(tr(S.retry)) { Task { await list.more() } }.button(.secondary).padding().accessibilityIdentifier("memories-more")
      }
    }
    .scrollPosition($scroll)
    // A search looks through every memory, so the pages not read yet are read.
    .task(id: typed.isEmpty) { if !typed.isEmpty { await list.all() } }
    .refreshable {
      await list.load()
      await recaps?.load()
    }
    .onAppear { cards.scroll = { scroll.scrollTo(id: $0) } }
  }
}

/// Where the cards of a list stand, for the memory that opens from one.
@MainActor
final class MemoryCards: MemoryPlaces {
  fileprivate var rects: [RemoteId: CGRect] = [:]
  fileprivate var scroll: (RemoteId) -> Void = { _ in }
  fileprivate let hidden = Hidden()

  @Observable final class Hidden { var memory: RemoteId? }

  func rect(_ memory: RemoteId) -> CGRect? {
    // Another memory than the one that was opened may be out of sight. What comes into sight with the next frame is no place yet.
    if rects[memory] == nil { scroll(memory) }
    return rects[memory]
  }

  func hide(_ memory: RemoteId?) { hidden.memory = memory }
}

private struct MemoryCardView: View {
  static let columns = [GridItem(.adaptive(minimum: 150), spacing: 12)]
  static let height = 220.0

  let model: MemoriesModel, memory: Memory, cards: MemoryCards, open: () -> Void
  @State private var image: CGImage?
  @Environment(\.displayScale) private var scale
  @Environment(\.strings) private var tr

  init(_ model: MemoriesModel, _ memory: Memory, _ cards: MemoryCards, open: @escaping () -> Void) {
    self.model = model
    self.memory = memory
    self.cards = cards
    self.open = open
    _image = State(initialValue: model.ports.pictures.peek(memory.cover, .card))
  }

  var body: some View {
    let rgb = MemoryPictures.color(memory.cover), dark = Color(uiColor: .shade(of: rgb)), title = model.words.listTitle(memory)
    Button {
      if Fingers.several { return }
      Haptics.shared.play(.tick)
      open()
    } label: {
      Color(uiColor: UIColor(rgb: rgb))
        .overlay { if let image { Image(decorative: image, scale: 1).resizable().scaledToFill() } }
        .overlay {
          LinearGradient(
            stops: [.init(color: .clear, location: 0.2), .init(color: dark.opacity(0.62), location: 0.72), .init(color: dark.opacity(0.94), location: 1)],
            startPoint: .top, endPoint: .bottom)
        }
        .overlay(alignment: .bottomLeading) {
          VStack(alignment: .leading, spacing: 4) {
            if model.words.hasCake(memory) { Image(systemName: "birthday.cake.fill") }
            Text(title).font(.body.weight(.bold)).kerning(-0.2).lineLimit(3).multilineTextAlignment(.leading)
          }
          .dynamicTypeSize(...DynamicTypeSize.accessibility2)
          .foregroundStyle(.white)
          .padding(.horizontal, 14).padding(.bottom, 11)
        }
        .overlay(alignment: .topTrailing) {
          if memory.isSaved { Image(systemName: "heart.fill").foregroundStyle(.white).shadow(radius: 4).padding(14) }
        }
        .frame(height: Self.height)
        .clipShape(.rect(cornerRadius: MemoryShape.cardCorner, style: .continuous))
        .contentShape(.rect(cornerRadius: MemoryShape.cardCorner, style: .continuous))
    }
    .buttonStyle(PressStyle(scale: MemoryShape.press))
    .opacity(cards.hidden.memory == memory.id ? 0 : 1)
    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { cards.rects[memory.id] = $0 }
    .onDisappear { cards.rects[memory.id] = nil }
    .accessibilityLabel(model.words.label(memory, title))
    .accessibilityValue(memory.isSaved ? tr(S.saved) : "")
    .accessibilityIdentifier("memory-card")
    .task(id: memory.cover.facts.contentVersion) {
      let side = Int(Self.height * scale)
      guard let found = await model.ports.pictures.get(memory.cover, .card, side: side), !Task.isCancelled, found !== image else { return }
      withAnimation(MotionPolicy.system.fade()) { image = found }
    }
  }
}

private struct MemorySkeleton: View {
  @Environment(\.strings) private var tr

  var body: some View {
    ScrollView {
      LazyVGrid(columns: MemoryCardView.columns, spacing: 12) {
        ForEach(0..<8, id: \.self) { _ in
          RoundedRectangle(cornerRadius: MemoryShape.cardCorner, style: .continuous).fill(.gray.opacity(0.16)).frame(height: MemoryCardView.height)
        }
      }
      .padding(16)
    }
    .scrollDisabled(true)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(tr(S.loading))
  }
}
#endif
