#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// Today's memories as a shelf of the Library: the lane of the Photos tab, and the way to all of them. Nothing while
/// there are none (no gap when empty).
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

/// Memories on the Collections page at a size that is cells of its grid (#1425): small, today's first memory as one card that
/// fills it; large, a card of the first four. Each opens as it does from the lane.
public struct MemoriesWidget: View {
  private let model: MemoriesModel
  private let size: WidgetSize
  private let all: () -> Void
  @Environment(\.strings) private var tr

  public init(_ model: MemoriesModel, size: WidgetSize, all: @escaping () -> Void) {
    self.model = model
    self.size = size
    self.all = all
  }

  public var body: some View {
    Group {
      if size == .small, !model.lane.isEmpty {
        Cards(model: model, count: 1, columns: 1, rows: 1)
      } else {
        SectionCard(tr(S.memories), symbol: "clock.arrow.circlepath", more: all) {
          if model.lane.isEmpty {
            SectionEmpty("clock.arrow.circlepath")
          } else {
            Cards(model: model, count: min(model.lane.count, 4), columns: 2, rows: 2)
          }
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("memories-widget")
  }

  /// The first `count` memories in at most `columns` × `rows` cards that fill the room: fewer take fewer, larger cards
  /// (`TileFit`), as tall as a lane's card is to its width where they can be.
  private struct Cards: View {
    let model: MemoriesModel
    let count: Int
    let columns: Int
    let rows: Int

    var body: some View {
      GeometryReader { room in
        let lines = TileFit.rows(
          count: count, maxColumns: columns, maxRows: rows, width: room.size.width, height: room.size.height, gap: 8,
          aspect: MemoryShape.card / (MemoryShape.laneHeight - MemoryShape.cardBelow), stretch: true)
        Lane(model: model, rows: lines, corner: rows == 1 ? Corner.large : Corner.medium)
      }
    }
  }

  private struct Lane: UIViewRepresentable {
    let model: MemoriesModel
    let rows: [Int]
    let corner: CGFloat
    func makeUIView(context: Context) -> MemoryLaneView { MemoryLaneView(model, rows: rows, gap: 8, corner: corner) }
    func updateUIView(_ view: MemoryLaneView, context: Context) { view.setRows(rows) }
  }
}
#endif
