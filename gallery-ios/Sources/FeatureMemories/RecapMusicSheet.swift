import GalleryStrings
import SwiftUI
import UIDesign

/// Which music plays under the recap, or none. It plays while one chooses.
struct RecapMusicSheet: View {
  let music: RecapMusic
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        ForEach(RecapTrack.all) { track in
          let words = track.words(tr)
          row(track, "music.note", words.name, words.mood)
        }
        row(nil, "speaker.slash", tr(S.recap_music_none), "")
      }
      .pageColor()
      .navigationTitle(tr(S.recap_music))
      .inlineTitle()
      .toolbar { ConfirmButton { dismiss() } }
    }
    .presentationDetents([.medium, .large])
  }

  private func row(_ track: RecapTrack?, _ symbol: String, _ name: String, _ mood: String) -> some View {
    let isChosen = music.chosen == track
    return Button { music.choose(track) } label: {
      HStack(spacing: 14) {
        Image(systemName: symbol).frame(width: 28).foregroundStyle(.tint)
        VStack(alignment: .leading, spacing: 2) {
          Text(name).foregroundStyle(.primary)
          if !mood.isEmpty { Text(mood).font(.subheadline).foregroundStyle(.secondary) }
        }
        Spacer(minLength: 8)
        if isChosen { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(.tint) }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(isChosen ? [.isButton, .isSelected] : .isButton)
    .accessibilityIdentifier("recap-music:\(track?.id ?? "none")")
  }
}
