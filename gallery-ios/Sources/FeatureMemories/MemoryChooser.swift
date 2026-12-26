#if canImport(UIKit)
import SwiftUI
import UIMotion

/// The photos of a collage, for a button that is about one of them.
struct MemoryChooser: View {
  struct Choice: Identifiable {
    let id: Int
    let image: CGImage?
    let label: String
    /// The heart it has. Nil where the button is not about that.
    let isFavorite: Bool?
  }

  let title: String
  let choices: [Choice]
  let choose: (Int) -> Void

  static let side = 72.0, gap = 10.0, inset = 14.0
  static func size(_ count: Int) -> CGSize {
    CGSize(width: Double(count) * side + Double(count - 1) * gap + 2 * inset, height: side + 2 * inset + 28)
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(title).font(.footnote.weight(.semibold)).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.7)
        .frame(height: 20).accessibilityAddTraits(.isHeader)
      HStack(spacing: Self.gap) {
        ForEach(choices) { choice in
          Button { choose(choice.id) } label: { thumbnail(choice) }
            .buttonStyle(.plain)
            .accessibilityLabel(choice.label)
            .accessibilityAddTraits(choice.isFavorite == true ? .isSelected : [])
            .accessibilityIdentifier("memory-choice-\(choice.id)")
        }
      }
    }
    .padding(Self.inset)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
    .dynamicTypeSize(...DynamicTypeSize.xLarge)
    .environment(\.colorScheme, .dark)
  }

  private func thumbnail(_ choice: Choice) -> some View {
    Color.white.opacity(0.15)
      .overlay {
        if let image = choice.image { Image(decorative: image, scale: 1).resizable().scaledToFill() }
      }
      .frame(width: Self.side, height: Self.side)
      .clipShape(.rect(cornerRadius: 14))
      .overlay(alignment: .bottomTrailing) {
        if let isFavorite = choice.isFavorite {
          Image(systemName: isFavorite ? "heart.fill" : "heart").font(.footnote.weight(.semibold)).foregroundStyle(.white)
            .shadow(color: .black.opacity(0.6), radius: 3).padding(6)
        }
      }
      .contentShape(.rect)
  }
}
#endif
