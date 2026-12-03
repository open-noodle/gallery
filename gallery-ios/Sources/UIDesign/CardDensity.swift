#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIMotion

/// How big the cards of a list are: a pinch steps between them, as it does between the Months and Years cards, and the smaller
/// they are the less they say.
public enum CardDensity: String, CaseIterable, Sendable {
  case large, medium, small

  /// Pinched apart.
  public var bigger: CardDensity? {
    switch self {
    case .large: nil
    case .medium: .large
    case .small: .medium
    }
  }

  /// Pinched together.
  public var smaller: CardDensity? {
    switch self {
    case .large: .medium
    case .medium: .small
    case .small: nil
    }
  }

  public var label: StringKey {
    switch self {
    case .large: S.cleanup_tile_size_large
    case .medium: S.cleanup_tile_size_medium
    case .small: S.cleanup_tile_size_small
    }
  }

  /// Columns of a phone: one, two, three.
  public var compactColumns: Int {
    switch self {
    case .large: 1
    case .medium: 2
    case .small: 3
    }
  }
}

/// The same three sizes for whoever cannot pinch: a part of the page's menu.
public struct CardDensityPicker: View {
  @Binding private var density: CardDensity
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ density: Binding<CardDensity>) { _density = density }

  public var body: some View {
    Picker(tr(S.cleanup_tile_size), selection: Binding { density } set: { to in withAnimation(policy.move(Motion.density)) { density = to } }) {
      ForEach(CardDensity.allCases, id: \.self) { Text(tr($0.label)).tag($0) }
    }
    .pickerStyle(.inline)
    .accessibilityIdentifier("card-density")
  }
}

/// Where each card of a pinchable list is, in the scroll view's own coordinates, so a pinch knows which card is under it.
@MainActor final class CardFrames<ID: Hashable> {
  var frames: [ID: CGRect] = [:]

  func card(at p: CGPoint) -> ID? {
    if let hit = frames.first(where: { $0.value.contains(p) }) { return hit.key }
    func far(_ r: CGRect) -> CGFloat { abs(r.midX - p.x) + abs(r.midY - p.y) }
    return frames.min { far($0.value) < far($1.value) }?.key
  }
}

extension EnvironmentValues {
  @Entry fileprivate var cardFrames: AnyObject? = nil
  /// A pinch is under way, or just ended: the cards take no tap, or the finger lifted last opened the card under it.
  @Entry fileprivate var cardTapsHeld = false
}

extension View {
  /// On the scroll view of a list of cards: a pinch apart makes them bigger, together smaller, one step per pinch, and the
  /// card under the fingers stays about where it was. Each card says where it is with `pinchableCard(_:)`.
  public func pinchesCards<ID: Hashable>(_ density: Binding<CardDensity>, id: ID.Type) -> some View {
    modifier(CardPinch<ID>(density: density))
  }

  /// A card of a list that `pinchesCards`, by the id of its `ForEach`.
  public func pinchableCard<ID: Hashable>(_ id: ID) -> some View { modifier(PinchableCard(id: id)) }
}

private struct PinchableCard<ID: Hashable>: ViewModifier {
  let id: ID
  @Environment(\.cardFrames) private var frames
  @Environment(\.cardTapsHeld) private var held

  func body(content: Content) -> some View {
    if let frames = frames as? CardFrames<ID> {
      content
        .allowsHitTesting(!held)
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .scrollView) } action: { frames.frames[id] = $0 }
        .onDisappear { frames.frames[id] = nil }
    } else {
      content
    }
  }
}

/// The same way round as the Months and Years cards, and the same threshold; unlike them, one step a pinch.
private struct CardPinch<ID: Hashable>: ViewModifier {
  @Binding var density: CardDensity
  @State private var frames = CardFrames<ID>()
  @State private var pull: CGFloat = 1
  @State private var at = UnitPoint.center
  @State private var pinching = false
  /// Taps wait a moment after a pinch: its fingers do not lift at once.
  @State private var holdsTaps = false
  @State private var release: Task<Void, Never>?
  /// One step a pinch: a long one does not run through all three.
  @State private var stepped = false
  @State private var size = CGSize(width: 1, height: 1)
  @Environment(\.motionPolicy) private var policy

  func body(content: Content) -> some View {
    ScrollViewReader { proxy in
      content
        .environment(\.cardFrames, frames)
        .environment(\.cardTapsHeld, pinching || holdsTaps)
        .scaleEffect(pull, anchor: at)
        .scrollDisabled(pinching)
        .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
        .simultaneousGesture(
          MagnifyGesture(minimumScaleDelta: 0.02)
            .onChanged { v in
              if !pinching {
                pinching = true
                release?.cancel()
                holdsTaps = true
              }
              at = v.startAnchor
              let g = v.magnification
              let to = stepped ? nil : g < 0.8 ? density.smaller : g > 1.25 ? density.bigger : nil
              if let to {
                stepped = true
                Haptics.shared.play(.tick)
                step(to, under: v.startLocation, proxy)
              } else if !stepped {
                pull = 1 + (g.clamped(0.7, 1.4) - 1) * 0.45
              }
            }
            .onEnded { _ in
              pinching = false
              stepped = false
              release = Task {
                try? await Task.sleep(for: GridTimes.tapsAfterPinch)
                if !Task.isCancelled { holdsTaps = false }
              }
              withAnimation(policy.move(Motion.recoil)) { pull = 1 }
            }
        )
    }
  }

  /// The card under the fingers keeps its place on the screen while the others move around it.
  private func step(_ to: CardDensity, under p: CGPoint, _ proxy: ScrollViewProxy) {
    let card = frames.card(at: p)
    let anchor = UnitPoint(x: 0.5, y: (p.y / max(1, size.height)).clamped(0, 1))
    withAnimation(policy.move(Motion.density)) {
      density = to
      pull = 1
      if let card { proxy.scrollTo(card, anchor: anchor) }
    }
  }
}

extension Comparable {
  fileprivate func clamped(_ lo: Self, _ hi: Self) -> Self { min(max(self, lo), hi) }
}
#endif
