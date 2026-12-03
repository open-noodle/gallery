#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIDesign

/// Today's memories as a shelf of the Library (20.1): the lane of the Photos tab, and the way to all of them. Nothing while
/// there are none (25.1: no gap when empty).
public struct MemoriesShelf: View {
  private let model: MemoriesModel
  private let all: () -> Void
  @Environment(\.strings) private var tr

  public init(_ model: MemoriesModel, all: @escaping () -> Void) {
    self.model = model
    self.all = all
  }

  public var body: some View {
    if !model.lane.isEmpty {
      VStack(alignment: .leading, spacing: 0) {
        ShelfTitle(tr(S.memories), more: all)
        Lane(model: model).frame(height: MemoryLaneView.height).accessibilityIdentifier("memories-shelf")
      }
    }
  }

  private struct Lane: UIViewRepresentable {
    let model: MemoriesModel
    func makeUIView(context: Context) -> MemoryLaneView { MemoryLaneView(model) }
    func updateUIView(_ view: MemoryLaneView, context: Context) {}
  }
}
#endif
