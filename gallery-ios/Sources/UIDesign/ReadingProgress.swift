import SwiftUI

/// Something is being read: what, and how far once it is known how much there is (`total` above 0). `count` says the two
/// numbers in the user's language.
public struct ReadingProgress: View {
  private let title: String
  private let seen: Int
  private let total: Int
  private let count: String

  public init(_ title: String, seen: Int, total: Int, count: String) {
    self.title = title
    self.seen = seen
    self.total = total
    self.count = count
  }

  public var body: some View {
    VStack(spacing: 10) {
      if total > 0 { ProgressView(value: Double(min(seen, total)), total: Double(total)) } else { ProgressView() }
      Text(title).multilineTextAlignment(.center)
      if total > 0 { Text(count).font(.footnote).foregroundStyle(.secondary).monospacedDigit() }
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 8)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("reading-library")
  }
}
