#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// The one-tap looks on small pictures, and how strong the chosen one is.
public struct LookPicker: View {
  /// Nil is the photo as it was taken.
  let pictures: [Look?: CGImage]
  let look: Look?
  let isOriginal: Bool
  let strength: Double
  let choose: (Look?, _ strength: Double) -> Void
  @Environment(\.strings) private var tr

  public init(pictures: [Look?: CGImage], look: Look?, isOriginal: Bool, strength: Double, choose: @escaping (Look?, _ strength: Double) -> Void) {
    self.pictures = pictures
    self.look = look
    self.isOriginal = isOriginal
    self.strength = strength
    self.choose = choose
  }

  public var body: some View {
    VStack(spacing: 12) {
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(alignment: .top, spacing: 10) {
          button(nil)
          ForEach(Look.allCases, id: \.self) { button($0) }
        }
        .padding(2)
      }
      if let look {
        VStack(alignment: .leading, spacing: 2) {
          HStack {
            Text(tr(S.editor_strength))
            Spacer()
            Text((strength / 100).formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)))
              .monospacedDigit().foregroundStyle(.secondary)
          }
          Slider(value: Binding { strength } set: { choose(look, $0) }, in: 10...100, step: 1)
            .accessibilityLabel(tr(S.editor_strength))
            .accessibilityIdentifier("look-strength")
        }
      }
    }
  }

  private func button(_ look: Look?) -> some View {
    PictureTile(
      picture: pictures[look], title: tr(name(look)), isChosen: look == nil ? isOriginal : self.look == look, id: "look-\(look?.rawValue ?? "original")"
    ) { choose(look, 100) }
  }

  private func name(_ look: Look?) -> StringKey {
    switch look {
    case nil: S.editor_look_original
    case .vivid: S.editor_look_vivid
    case .warm: S.editor_look_warm
    case .cool: S.editor_look_cool
    case .golden: S.editor_look_golden
    case .soft: S.editor_look_soft
    case .film: S.editor_look_film
    case .faded: S.editor_look_faded
    case .dramatic: S.editor_look_dramatic
    case .mono: S.editor_look_mono
    case .noir: S.editor_look_noir
    }
  }
}

/// A choice shown on a small picture of the photo.
public struct PictureTile: View {
  let picture: CGImage?
  let title: String
  let isChosen: Bool
  let id: String
  let choose: () -> Void
  @ScaledMetric(relativeTo: .caption) private var side: CGFloat = 68
  @Environment(\.accent) private var accent

  public init(picture: CGImage?, title: String, isChosen: Bool, id: String, choose: @escaping () -> Void) {
    self.picture = picture
    self.title = title
    self.isChosen = isChosen
    self.id = id
    self.choose = choose
  }

  public var body: some View {
    Button(action: choose) {
      VStack(spacing: 4) {
        Group {
          if let picture {
            Image(decorative: picture, scale: 1).resizable().scaledToFill()
          } else {
            Color.primary.opacity(0.08)
          }
        }
        .frame(width: side, height: side)
        .clipShape(.rect(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(isChosen ? accent.color : .clear, lineWidth: 2.5) }
        Text(title).font(.caption.weight(isChosen ? .semibold : .regular)).lineLimit(1)
      }
      .frame(minWidth: side)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier(id)
  }
}
#endif
