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
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ model: SelectionModel) { self.model = model }

  public var body: some View {
    VStack {
      Spacer()
      if model.grid.selecting {
        HStack(spacing: 0) {
          ForEach(offer.bar, id: \.self) { item in
            if item == .action(.share) { share(item) } else { button(item) }
          }
          if !offer.menu.isEmpty || !extras.isEmpty { more }
        }
        .padding(.horizontal, 8)
        .frame(minHeight: Approved.Selection.bar)
        .glassEffect(.regular, in: .capsule)
        .padding(.horizontal, 20)
        .padding(.bottom, 4)
        .frame(maxWidth: Approved.Selection.barWidth)
        .dynamicTypeSize(...DynamicTypeSize.accessibility2)
        .allowsHitTesting(!model.grid.isFlying)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(tr(S.actions))
        .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
      }
    }
  }

  private var offer: SelectionOffer {
    var offer = model.facts.offer
    if let heart = model.pendingHeart { offer.favorite = !heart }
    return offer
  }

  private var extras: [SelectionMore] { model.actions.hooks.more.filter { $0.shows() } }

  private func button(_ item: SelectionItem) -> some View {
    Button { model.perform(item) } label: { label(item) }
      .buttonStyle(BarPress())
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
    .buttonStyle(BarPress())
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
      ForEach(extras) { extra in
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
    .buttonStyle(BarPress())
    .menuIndicator(.hidden)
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

/// The prototype's press.
private struct BarPress: ButtonStyle {
  @Environment(\.motionPolicy) private var policy
  func makeBody(configuration c: Configuration) -> some View {
    c.label.scaleEffect(c.isPressed && !policy.reduced ? Approved.Selection.press : 1)
      .animation(policy.move(Motion.bouncy), value: c.isPressed)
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
