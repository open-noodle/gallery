#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// Every emoji this device has a picture for, to stick on a photo or a collage.
struct StickerSheet: View {
  let tools: MarkupTools
  @State private var query = ""
  @State private var memory: StickerMemory
  /// Looked at once: new emoji are tried out to see whether there is a picture of them.
  @State private var groups: [(group: EmojiGroup, emoji: [Emoji])] = []
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @Environment(\.dismiss) private var dismiss
  @ScaledMetric(relativeTo: .title) private var cell: CGFloat = 46

  init(tools: MarkupTools) {
    self.tools = tools
    _memory = State(initialValue: tools.kept.stickers())
  }

  var body: some View {
    NavigationStack {
      ScrollViewReader { list in
        VStack(spacing: 0) {
          if found == nil { tabs(list) }
          ScrollView { content.padding(.horizontal, 14).padding(.bottom, 24) }
        }
      }
      .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: tr(S.editor_sticker_search))
      .autocorrectionDisabled()
      .navigationTitle(tr(S.editor_markup_sticker)).inlineTitle()
      .toolbar {
        CancelButton { dismiss() }
        ToolbarItem(placement: .primaryAction) { tones }
      }
    }
    .presentationDetents([.medium, .large])
    .task { groups = await Self.drawn() }
    .task { await tools.own?.load() }
  }

  /// Nil while nothing is searched for.
  private var found: [Emoji]? {
    query.contains { !$0.isWhitespace } ? groups.flatMap(\.emoji).filter { $0.matches(query) } : nil
  }

  @concurrent private static func drawn() async -> [(group: EmojiGroup, emoji: [Emoji])] {
    EmojiGroup.allCases.map { group in (group, Emoji.all(group).filter { !$0.isRecent || MarkupDrawing.hasPicture($0.emoji) }) }
  }

  @ViewBuilder private var content: some View {
    if let found {
      if found.isEmpty {
        Text(tr(S.no_results)).foregroundStyle(.secondary).padding(.top, 40).accessibilityIdentifier("sticker-none")
      } else {
        grid(found)
      }
    } else {
      LazyVStack(alignment: .leading, spacing: 8) {
        if let own = tools.own, own.isKnown { OwnStickerGrid(own: own, cell: cell) { tools.add(picture: $0) } }
        if !memory.recent.isEmpty {
          title(S.recent)
          // They have the tone they were used with.
          grid(memory.recent.map { Emoji($0) })
        }
        ForEach(groups, id: \.group) { group, emoji in
          title(name(group)).id(group)
          grid(emoji)
        }
      }
    }
  }

  private func title(_ key: StringKey) -> some View {
    Text(tr(key)).font(.headline).padding(.top, 12).accessibilityAddTraits(.isHeader)
  }

  private func grid(_ all: [Emoji]) -> some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: cell), spacing: 4)], spacing: 4) {
      ForEach(all, id: \.emoji) { each in
        let shown = each.with(tone: memory.tone)
        Button { tools.add(sticker: shown) } label: {
          Text(shown).font(.system(size: cell * 0.68)).frame(maxWidth: .infinity, minHeight: cell).contentShape(.rect)
        }
        .buttonStyle(PressStyle())
        // The system reads an emoji out in the user's language.
        .accessibilityLabel(shown)
        .accessibilityIdentifier("sticker-\(shown)")
      }
    }
  }

  private func tabs(_ list: ScrollViewProxy) -> some View {
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 4) {
        ForEach(EmojiGroup.allCases, id: \.self) { group in
          Button { list.scrollTo(group, anchor: .top) } label: {
            Image(systemName: symbol(group)).font(.title3).foregroundStyle(.secondary).frame(width: 44, height: 44)
          }
          .buttonStyle(.plain)
          .accessibilityLabel(tr(name(group)))
          .accessibilityIdentifier("sticker-group-\(group.rawValue)")
        }
      }
      .padding(.horizontal, 10)
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.editor_sticker_groups))
  }

  private var tones: some View {
    Menu {
      Picker(tr(S.editor_sticker_tone), selection: Binding { memory.tone } set: { keep($0) }) {
        ForEach(Emoji.tones.indices, id: \.self) { tone in
          Text(Emoji("✋", hasTone: true).with(tone: tone) + " " + tr(S.editor_sticker_tone_number, ["number": .number(tone + 1)])).tag(tone)
        }
      }
    } label: {
      Text(Emoji("✋", hasTone: true).with(tone: memory.tone))
    }
    .accessibilityLabel(tr(S.editor_sticker_tone))
    .accessibilityIdentifier("sticker-tone")
  }

  private func keep(_ tone: Int) {
    memory.tone = tone
    tools.kept.keepStickers(memory)
  }

  private func name(_ group: EmojiGroup) -> StringKey {
    switch group {
    case .smileys: S.editor_sticker_smileys
    case .people: S.editor_sticker_people
    case .animals: S.editor_sticker_animals
    case .food: S.editor_sticker_food
    case .travel: S.editor_sticker_travel
    case .activities: S.editor_sticker_activities
    case .objects: S.editor_sticker_objects
    case .symbols: S.editor_sticker_symbols
    case .flags: S.editor_sticker_flags
    }
  }

  private func symbol(_ group: EmojiGroup) -> String {
    switch group {
    case .smileys: "face.smiling"
    case .people: "hand.wave"
    case .animals: "pawprint"
    case .food: "fork.knife"
    case .travel: "car"
    case .activities: "soccerball"
    case .objects: "lightbulb"
    case .symbols: "heart"
    case .flags: "flag"
    }
  }
}
#endif
