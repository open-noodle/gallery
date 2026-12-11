#if canImport(UIKit)
import SwiftUI
import UIMotion

extension View {
  /// A list page while its search is open (search spec 6.9): its last rows clear the field at the bottom, and when the search
  /// ends the list stands where it stood when the search began, whatever the filtering did to it meanwhile. On the scroll view
  /// of the list.
  public func listSearching(_ isOn: Bool) -> some View { modifier(ListSearching(isOn: isOn)) }
}

private struct ListSearching: ViewModifier {
  let isOn: Bool
  @State private var position = ScrollPosition()
  /// How far down the list is now, from its top.
  @State private var y: CGFloat = 0
  /// Where it stood when the search began.
  @State private var kept: CGFloat?

  func body(content: Content) -> some View {
    content
      .scrollPosition($position)
      .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, now in y = now }
      .contentMargins(.bottom, isOn ? Approved.Search.listRoom : 0, for: .scrollContent)
      .onChange(of: isOn) { _, on in
        if on { return kept = y }
        guard let back = kept else { return }
        kept = nil
        // Once the whole list is laid out again: until then the list is no longer than what matched.
        Task { @MainActor in
          await Task.yield()
          position.scrollTo(y: back)
        }
      }
  }
}
#endif
