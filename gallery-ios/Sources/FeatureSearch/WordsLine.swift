import Foundation
import SwiftUI

/// A name with what stands at its row's end, such as its count: beside it, or under it where a word of the name would not fit
/// beside it, as at large text. So a name breaks between words only.
struct WordsLine<End: View>: View {
  let name: String
  @ViewBuilder let end: End

  var body: some View {
    BesideOrUnder(spacing: 8) {
      // A button centers its label's lines.
      Text(name).foregroundStyle(.primary).multilineTextAlignment(.leading)
      end
      // Never drawn: they tell the layout how wide the words are, in the font of the name.
      ForEach(Array(Self.words(name).enumerated()), id: \.offset) { Text($0.element).lineLimit(1).hidden() }
    }
  }

  /// The parts of a text between which a line may break: after a space, after a hyphen, between Chinese characters.
  static func words(_ text: String) -> [String] {
    let whole = text as NSString
    let tokens = CFStringTokenizerCreate(nil, whole, CFRange(location: 0, length: whole.length), kCFStringTokenizerUnitLineBreak, nil)
    var words: [String] = []
    while CFStringTokenizerAdvanceToNextToken(tokens) != [] {
      let range = CFStringTokenizerGetCurrentTokenRange(tokens)
      let word = whole.substring(with: NSRange(location: range.location, length: range.length)).trimmingCharacters(in: .whitespacesAndNewlines)
      if !word.isEmpty { words.append(word) }
    }
    return words
  }
}

/// The second view at the trailing edge, beside the first; under it where that would leave the first less than it needs. That is
/// the widest of the views after the two, which are only measured, or without any the first's own smallest width.
struct BesideOrUnder: Layout {
  let spacing: CGFloat

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache _: inout ()) -> CGSize {
    guard let (first, end) = pair(subviews) else { return subviews.first?.sizeThatFits(proposal) ?? .zero }
    let last = end.sizeThatFits(.unspecified)
    let least = needs(subviews) + spacing + last.width
    let width = proposal.width ?? first.sizeThatFits(.unspecified).width + spacing + last.width
    // Asked for its smallest: the width up to which the two stand side by side.
    guard width > 0 else { return CGSize(width: least, height: last.height) }
    let isUnder = width < least
    let height = first.sizeThatFits(ProposedViewSize(width: isUnder ? width : width - spacing - last.width, height: nil)).height
    return CGSize(width: width, height: isUnder ? height + last.height : max(height, last.height))
  }

  func placeSubviews(in bounds: CGRect, proposal _: ProposedViewSize, subviews: Subviews, cache _: inout ()) {
    guard let (first, end) = pair(subviews) else { return subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(bounds.size)) ?? () }
    let last = end.sizeThatFits(.unspecified)
    let isUnder = bounds.width < needs(subviews) + spacing + last.width
    let room = ProposedViewSize(width: isUnder ? bounds.width : bounds.width - spacing - last.width, height: nil)
    first.place(at: CGPoint(x: bounds.minX, y: isUnder ? bounds.minY : bounds.midY), anchor: isUnder ? .topLeading : .leading, proposal: room)
    end.place(at: CGPoint(x: bounds.maxX, y: isUnder ? bounds.maxY : bounds.midY), anchor: isUnder ? .bottomTrailing : .trailing, proposal: ProposedViewSize(last))
  }

  /// Without a second view that is there (an `EmptyView` is none) there is nothing to put beside.
  private func pair(_ subviews: Subviews) -> (LayoutSubview, LayoutSubview)? { subviews.count > 1 ? (subviews[0], subviews[1]) : nil }

  private func needs(_ subviews: Subviews) -> CGFloat {
    subviews.count > 2 ? subviews.dropFirst(2).map { $0.sizeThatFits(.unspecified).width.rounded(.up) }.max() ?? 0 : subviews[0].sizeThatFits(.zero).width
  }
}
