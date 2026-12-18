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

/// Memories on the Collections page at a size that is cells of its grid (#1425), in the shelf's look: its title, then today's
/// memories as the lane's cards, with the lane's corners, side by side. Small, one; large, three as tall as the lane's; extra large, two
/// rows of two, larger than the lane's. Fewer
/// memories take fewer, larger cards. Each opens as it does from the lane.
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

  /// How many, in how many columns and rows, at each size.
  public static func fit(_ size: WidgetSize) -> SectionFit {
    switch size {
    case .small: SectionFit(columns: 1, rows: 1)
    case .xlarge: SectionFit(columns: 2, rows: 2)
    default: SectionFit(columns: 3, rows: 1)
    }
  }

  public var body: some View {
    let fit = Self.fit(size)
    SectionWidget(tr(S.memories), more: all) {
      if model.lane.isEmpty {
        SectionEmpty("clock.arrow.circlepath")
      } else {
        // The lane's corner.
        let corner = MemoryShape.cardCorner
        Cards(model: model, count: min(model.lane.count, fit.most), columns: fit.columns, rows: fit.rows, corner: corner)
      }
    }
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
    let corner: CGFloat

    var body: some View {
      GeometryReader { room in
        let lines = TileFit.rows(
          count: count, maxColumns: columns, maxRows: rows, width: room.size.width, height: room.size.height, gap: Self.gap,
          aspect: MemoryShape.card / (MemoryShape.laneHeight - MemoryShape.cardBelow), stretch: true)
        Lane(model: model, rows: lines, corner: corner)
      }
    }

    static let gap = MemoryShape.cardGap
  }

  private struct Lane: UIViewRepresentable {
    let model: MemoriesModel
    let rows: [Int]
    let corner: CGFloat
    func makeUIView(context: Context) -> MemoryLaneView { MemoryLaneView(model, rows: rows, gap: MemoryShape.cardGap, corner: corner) }
    func updateUIView(_ view: MemoryLaneView, context: Context) { view.setRows(rows) }
  }
}
#endif
