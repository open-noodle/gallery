import GalleryStrings
import SwiftUI
import UIDesign
import UniformTypeIdentifiers

/// Which music plays under the recap or the memory, or none. It plays while one chooses.
struct RecapMusicSheet: View {
  let music: RecapMusic
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @State private var isPicking = false

  var body: some View {
    NavigationStack {
      List {
        if let suited = music.suited {
          row("picked", music.isPicked, "wand.and.stars", tr(S.memory_music_picked), suited.words(tr).name) { music.choosePicked() }
        }
        ForEach(RecapTrack.all) { track in
          let words = track.words(tr)
          row(.loop(track), "music.note", words.name, words.mood)
        }
        if let own = music.own {
          HStack(spacing: 8) {
            row(.own(own), "music.note", own.name, music.hasFailed ? tr(S.recap_music_failed) : tr(S.recap_music_own))
            Button(tr(S.change)) { isPicking = true }
              .buttonStyle(.borderless)
              .accessibilityIdentifier("recap-music-change")
          }
        } else {
          Button { isPicking = true } label: {
            label("plus", tr(S.recap_music_own), music.hasFailed ? tr(S.recap_music_failed) : tr(S.recap_music_own_mood))
          }
          .buttonStyle(.plain)
          .accessibilityElement(children: .combine)
          .accessibilityIdentifier("recap-music-add")
        }
        row(nil, "speaker.slash", tr(S.recap_music_none), tr(S.recap_music_none_mood))
      }
      .pageColor()
      .navigationTitle(tr(S.recap_music))
      .inlineTitle()
      .toolbar { ConfirmButton { dismiss() } }
    }
    .presentationDetents([.medium, .large])
    .fileImporter(isPresented: $isPicking, allowedContentTypes: [.audio]) { result in
      if case .success(let url) = result { Task { await music.add(url) } }
    }
  }

  private func label(_ symbol: String, _ name: String, _ mood: String, isChosen: Bool = false) -> some View {
    HStack(spacing: 14) {
      Image(systemName: symbol).frame(width: 28).foregroundStyle(.tint)
      VStack(alignment: .leading, spacing: 2) {
        Text(name).foregroundStyle(.primary)
        Text(mood).font(.subheadline).foregroundStyle(.secondary)
      }
      Spacer(minLength: 8)
      if isChosen { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(.tint) }
    }
    .contentShape(.rect)
  }

  private func row(_ song: RecapSong?, _ symbol: String, _ name: String, _ mood: String) -> some View {
    row(song?.id ?? "none", !music.isPicked && music.chosen == song, symbol, name, mood) { music.choose(song) }
  }

  private func row(_ id: String, _ isChosen: Bool, _ symbol: String, _ name: String, _ mood: String, choose: @escaping () -> Void) -> some View {
    Button(action: choose) { label(symbol, name, mood, isChosen: isChosen) }
      .buttonStyle(.plain)
      .accessibilityElement(children: .combine)
      .accessibilityAddTraits(isChosen ? [.isButton, .isSelected] : .isButton)
      .accessibilityIdentifier("recap-music:\(id)")
  }
}
