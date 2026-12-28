#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIEditing

/// The lenses, each shown on the face it goes on.
struct LensControls: View {
  let model: EditorModel
  @State private var pictures: [LensId?: CGImage] = [:]
  @State private var words = ""
  @FocusState private var isTyping: Bool
  @Environment(\.strings) private var tr
  @Environment(\.displayScale) private var scale

  /// What the pictures show.
  private struct Shown: Equatable {
    var eyes: [Double]?
    var text: String
  }

  private var shown: Shown {
    Shown(eyes: model.markup.lenses.first?.points ?? model.faces.first, text: model.lensText)
  }

  var body: some View {
    let lens = model.lens, strength = model.markup.lenses.first?.opacity ?? 100
    VStack(alignment: .leading, spacing: 12) {
      ScrollView(.horizontal, showsIndicators: false) {
        LazyHGrid(rows: [GridItem(.fixed(row), spacing: 10), GridItem(.fixed(row))], alignment: .top, spacing: 10) {
          tile(nil, S.none)
          ForEach(LensId.allCases, id: \.self) { tile($0, $0.title) }
        }
        .padding(2)
      }
      .frame(height: row * 2 + 14)
      .accessibilityElement(children: .contain)
      .accessibilityLabel(tr(S.editor_lenses))
      if let hint {
        HStack(spacing: 8) {
          if model.lensFaces == .looking { ProgressView().controlSize(.small) }
          Text(tr(hint)).font(.footnote).foregroundStyle(.secondary)
        }
        .accessibilityIdentifier("lens-hint")
      }
      if lens?.lens.hasText ?? false {
        TextField(tr(S.editor_markup_text), text: $words)
          .focused($isTyping)
          .submitLabel(.done)
          .padding(.horizontal, 12).padding(.vertical, 8)
          .background(Color.primary.opacity(0.1), in: .rect(cornerRadius: 12))
          .accessibilityIdentifier("lens-text")
          .onChange(of: words) { if words != model.lensText { model.setLensText(words, isDone: false) } }
          .onChange(of: model.lensText, initial: true) { words = model.lensText }
          .onChange(of: isTyping) { if !isTyping { model.setLensText(words) } }
      }
      if lens != nil {
        VStack(alignment: .leading, spacing: 2) {
          HStack {
            Text(tr(S.editor_strength))
            Spacer()
            Text((strength / 100).formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)))
              .monospacedDigit().foregroundStyle(.secondary)
          }
          Slider(value: Binding { strength } set: { model.markup.setLensStrength($0.rounded(), isDone: false) }, in: 10...100, step: 1) {
            if !$0 { model.markup.setLensStrength(model.markup.lenses.first?.opacity ?? 100) }
          }
          .accessibilityLabel(tr(S.editor_strength))
          .accessibilityIdentifier("lens-strength")
        }
      }
    }
    .disabled(model.tools[.lenses] != .available)
    .task { await model.findFaces() }
    .task(id: shown) {
      // A finger that pulls at an eye would draw all of them all the time.
      if !pictures.isEmpty { try? await Task.sleep(for: .milliseconds(200)) }
      if Task.isCancelled { return }
      let made = await model.lensPictures(shown.eyes, side: Int(76 * scale))
      if !Task.isCancelled { pictures = made }
    }
  }

  @ScaledMetric(relativeTo: .caption) private var row: CGFloat = 90

  private func tile(_ lens: LensId?, _ title: StringKey) -> some View {
    PictureTile(
      picture: pictures[lens], title: tr(title), isChosen: model.lens == lens && model.waitingLens == nil, id: "lens-\(lens?.rawValue ?? "none")"
    ) { model.wear(lens) }
      .overlay(alignment: .top) { if lens != nil, model.waitingLens == lens { ProgressView().padding(.top, 24) } }
  }

  private var hint: StringKey? {
    if model.lensFaces == .looking { return S.editor_lens_looking }
    if model.lens != nil { return S.editor_lens_move }
    return model.faces.isEmpty ? S.editor_lens_no_face : nil
  }
}

extension LensId {
  var title: StringKey {
    switch self {
    case .freckles: S.editor_lens_freckles
    case .blinds: S.editor_lens_blinds
    case .softHeart: S.editor_lens_soft_heart
    case .smileys: S.editor_lens_smileys
    case .heartHalo: S.editor_lens_heart_halo
    case .retro: S.editor_lens_retro
    case .time: S.editor_lens_time
    case .grin: S.editor_lens_grin
    case .cat: S.editor_lens_cat
    case .bunny: S.editor_lens_bunny
    case .flowerCrown: S.editor_lens_flower_crown
    case .heartEyes: S.editor_lens_heart_eyes
    case .shades: S.editor_lens_shades
    case .moustache: S.editor_lens_moustache
    case .party: S.editor_lens_party
    case .crown: S.editor_lens_crown
    case .santa: S.editor_lens_santa
    case .reindeer: S.editor_lens_reindeer
    case .astronaut: S.editor_lens_astronaut
    case .bigEyes: S.editor_lens_big_eyes
    case .tinyFace: S.editor_lens_tiny_face
    case .bigMouth: S.editor_lens_big_mouth
    }
  }
}
#endif
