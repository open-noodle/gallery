#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// What can be done with the photos, where the tab bar was: the prototype's, with the rest under More.
public struct SelectionBar: View {
  private let model: SelectionModel
  private let search: (() -> Void)?
  private let isInline: Bool
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  /// `search` opens search with the selection, its actions first (search spec 6.10): the bar's search button. `inline`: the
  /// capsule alone, for search to stand above its field.
  public init(_ model: SelectionModel, search: (() -> Void)? = nil, inline: Bool = false) {
    self.model = model
    self.search = search
    isInline = inline
  }

  public var body: some View {
    if isInline {
      if model.grid.selecting { capsule }
    } else {
      VStack {
        Spacer()
        if model.grid.selecting {
          capsule
            .padding(.horizontal, 20)
            .padding(.bottom, 4)
            .frame(maxWidth: Approved.Selection.barWidth)
            .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        }
      }
    }
  }

  private var capsule: some View {
    HStack(spacing: 0) {
      ForEach(offer.bar, id: \.self) { item in
        if item == .action(.share) { share(item) } else { button(item) }
      }
      if !offer.menu.isEmpty || !extras.isEmpty { more }
      if let search { searchButton(search) }
    }
    .padding(.horizontal, 8)
    .frame(minHeight: Approved.Selection.bar)
    .glassEffect(.regular, in: .capsule)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .allowsHitTesting(!model.grid.isFlying)
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.actions))
  }

  /// Search with the selection: the typing panel opens with its actions first (6.10).
  private func searchButton(_ run: @escaping () -> Void) -> some View {
    Button(action: run) { BarLabel(title: tr(S.search), symbol: "magnifyingglass", isOff: false, tint: .primary) }
      .buttonStyle(PressStyle(scale: Approved.Selection.press))
      .accessibilityLabel(tr(S.search))
      .accessibilityIdentifier("selection-search")
  }

  private var offer: SelectionOffer {
    var offer = model.facts.offer
    if let heart = model.pendingHeart { offer.favorite = !heart }
    return offer
  }

  private var extras: [SelectionMore] { model.actions.hooks.more.filter { $0.shows() } }

  private func button(_ item: SelectionItem) -> some View {
    Button { model.perform(item) } label: { label(item) }
      .buttonStyle(PressStyle(scale: Approved.Selection.press))
      .keyboardShortcut(item == .action(.delete) ? KeyboardShortcut(.delete, modifiers: []) : nil)
      .modifier(BarItem(model: model, item: item, title: tr(offer.title(item))))
  }

  /// Held, it asks for the quality.
  private func share(_ item: SelectionItem) -> some View {
    Menu {
      Button(tr(S.select_quality), systemImage: "slider.horizontal.3") { model.perform(item, asksQuality: true) }
    } label: {
      label(item)
    } primaryAction: {
      model.perform(item)
    }
    .buttonStyle(PressStyle(scale: Approved.Selection.press))
    .menuIndicator(.hidden)
    .tint(.primary)
    .modifier(BarItem(model: model, item: item, title: tr(offer.title(item))))
  }

  private var more: some View {
    Menu {
      ForEach(offer.menu, id: \.self) { item in
        let off = model.actions.isDisabled(item)
        Button(role: offer.isDestructive(item) ? .destructive : nil) { model.perform(item) } label: {
          Text(tr(offer.title(item)))
          if off { Text(tr(S.offline)) }
          Image(systemName: offer.symbol(item))
        }
        .disabled(off)
        .accessibilityIdentifier("selection-\(SelectionModel.name(item))")
      }
      // The menu opens up from the bar, in the system's priority order: the item written last stands at the top. The hooks'
      // items come in reading order (the rotations: left, right, 180°), so they go in reversed to read top to bottom.
      ForEach(extras.reversed()) { extra in
        let off = extra.needsServer && model.actions.ports.isOffline()
        Button { model.perform(extra) } label: {
          Text(tr(extra.title))
          if off { Text(tr(S.offline)) }
          Image(systemName: extra.symbol)
        }
        .disabled(off)
        .accessibilityIdentifier("selection-\(extra.id)")
      }
    } label: {
      BarLabel(title: tr(S.more), symbol: "ellipsis", isOff: false, tint: .primary)
    }
    .buttonStyle(PressStyle(scale: Approved.Selection.press))
    .menuIndicator(.hidden)
    .menuOrder(.priority)
    .tint(.primary)
    .accessibilityLabel(tr(S.more))
    .accessibilityIdentifier("selection-more")
    .modifier(Anchor(model: model, name: SelectionModel.more))
  }

  private func label(_ item: SelectionItem) -> some View {
    let off = model.actions.isDisabled(item)
    return BarLabel(
      title: off ? tr(S.offline) : tr(offer.title(item)), symbol: offer.symbol(item), isOff: off,
      tint: offer.isDestructive(item) ? .red : .primary
    )
  }
}

private struct BarLabel: View {
  let title: String
  let symbol: String
  let isOff: Bool
  let tint: Color
  @Environment(\.dynamicTypeSize) private var type
  @ScaledMetric(relativeTo: .caption2) private var size = Approved.Selection.label

  var body: some View {
    VStack(spacing: 4) {
      Image(systemName: symbol).font(.system(size: Approved.Selection.symbol, weight: .medium)).frame(height: 24)
        .contentTransition(.symbolEffect(.replace))
        .symbolSays(title)
      // With the largest type the symbols alone stand there, and say their names when they are held.
      if !type.isAccessibilitySize {
        Text(title).font(.system(size: min(size, 14), weight: .medium)).lineLimit(1).minimumScaleFactor(0.7)
      }
    }
    .foregroundStyle(tint)
    .frame(maxWidth: .infinity, minHeight: 44)
    .contentShape(Rectangle())
    .opacity(isOff ? 0.4 : 1)
    .accessibilityShowsLargeContentViewer { Label(title, systemImage: symbol) }
  }
}

private struct BarItem: ViewModifier {
  let model: SelectionModel
  let item: SelectionItem
  let title: String
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    let off = model.actions.isDisabled(item)
    content.disabled(off)
      .accessibilityLabel(title)
      .accessibilityValue(off ? tr(S.offline) : "")
      .accessibilityIdentifier("selection-\(SelectionModel.name(item))")
      .modifier(Anchor(model: model, name: SelectionModel.name(item)))
  }
}

private struct Anchor: ViewModifier {
  let model: SelectionModel
  let name: String

  func body(content: Content) -> some View {
    content.onGeometryChange(for: CGPoint.self) {
      let frame = $0.frame(in: .global)
      return CGPoint(x: frame.midX, y: frame.midY - Approved.Selection.aim)
    } action: {
      model.flights.buttons[name] = $0
    }
  }
}
#endif
