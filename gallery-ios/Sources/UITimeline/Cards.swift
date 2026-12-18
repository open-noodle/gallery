#if canImport(UIKit)
import CoreModel
import GalleryImages
import SwiftUI
import UIDesign
import UIMotion

/// Caption color taken from a photo, dark enough for white text.
public func captionShade(_ rgb: UInt32) -> Color {
  var h = HSV(rgb)
  h.v = min(h.v, 0.2)
  return Color(uiColor: h.ui)
}

/// A cover with its name over it, darkened toward the bottom (the prototype's `Captioned`): the Library's quick lists and
/// pins, and the Collections page's widgets.
public struct Captioned: View {
  let thumbs: Thumbs
  let cover: RowKey?
  let color: UInt32
  let title: String
  var sub: String?
  var symbol: String?

  public init(thumbs: Thumbs, cover: RowKey?, color: UInt32, title: String, sub: String? = nil, symbol: String? = nil) {
    self.thumbs = thumbs
    self.cover = cover
    self.color = color
    self.title = title
    self.sub = sub
    self.symbol = symbol
  }

  public var body: some View {
    let dark = captionShade(color == 0 ? 0x333333 : color)
    PhotoCover(thumbs, cover, color: color)
      .overlay {
        LinearGradient(
          stops: [.init(color: .clear, location: 0.2), .init(color: dark.opacity(0.62), location: 0.72), .init(color: dark.opacity(0.94), location: 1)],
          startPoint: .top, endPoint: .bottom)
      }
      .overlay(alignment: .bottomLeading) {
        HStack(spacing: 7) {
          if let symbol { Image(systemName: symbol).font(.footnote.weight(.semibold)) }
          VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(2).minimumScaleFactor(0.8)
            if let sub { Text(sub).font(.footnote.weight(.medium)).opacity(0.85).lineLimit(1) }
          }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14).padding(.bottom, 11)
      }
  }
}

/// A photo filling its frame, for cards: color, then hash, then the picture.
public struct PhotoCover: View {
  private let thumbs: Thumbs
  private let key: RowKey?
  private let color: UInt32
  private let size: Covers.Size
  @State private var img: CGImage?
  @State private var loaded: RowKey?
  @Environment(\.motionPolicy) private var policy

  /// `color` is 0xRRGGBB, 0 where it is not known. Without a key it is a place where a photo may come to be.
  public init(_ thumbs: Thumbs, _ key: RowKey?, color: UInt32, _ size: Covers.Size = .small) {
    self.thumbs = thumbs
    self.key = key
    self.color = color
    self.size = size
  }

  public var body: some View {
    let now = key.flatMap { loaded == $0 ? img : thumbs.covers.peek($0, size) }
    Color(rgb: color == 0 ? 0x777777 : color).opacity(key == nil ? 0.16 : 1)
      .overlay {
        if let key, now == nil, let h = thumbs.placeholder(key) { Image(decorative: h, scale: 1).resizable().scaledToFill() }
        if let now { Image(decorative: now, scale: 1).resizable().scaledToFill().transition(.opacity) }
        if key == nil { Image(systemName: "photo.on.rectangle.angled").font(.title2).foregroundStyle(.secondary) }
      }
      .clipped()
      .accessibilityHidden(true)
      .task(id: key) {
        guard let key, thumbs.covers.peek(key, size) == nil else { return }
        guard let i = await thumbs.covers.load(key, size), !Task.isCancelled else { return }
        withAnimation(policy.fade(Motion.base)) {
          img = i
          loaded = key
        }
      }
  }
}

/// Where the page that is opened grows out of. The list that shows sets it, and a page takes it when it is made: what is pushed
/// does not see the list's environment.
@MainActor public enum ZoomOrigin { public static var space: Namespace.ID? }

extension View {
  /// The page grows out of this card.
  @ViewBuilder public func zoomSource(_ id: some Hashable, in space: Namespace.ID?, radius: CGFloat) -> some View {
    if let space {
      matchedTransitionSource(id: id, in: space) { $0.clipShape(.rect(cornerRadius: radius, style: .continuous)) }
    } else {
      self
    }
  }

  /// Without a card that leads to it, it comes as the system's pages do.
  @ViewBuilder public func zoomPage(_ id: some Hashable, in space: Namespace.ID?) -> some View {
    #if os(iOS)
      if let space { navigationTransition(.zoom(sourceID: id, in: space)) } else { self }
    #else
      self
    #endif
  }
}

/// People in a row, overlapping, at most `most` of them.
public struct MemberCircles: View {
  private let people: [ShellPerson]
  private let size: CGFloat
  private let most: Int
  @Environment(\.strings) private var tr

  public init(_ people: [ShellPerson], size: CGFloat = 30, most: Int = 4) {
    self.people = people
    self.size = size
    self.most = most
  }

  public var body: some View {
    HStack(spacing: -size * 0.3) {
      ForEach(Array(people.prefix(most).enumerated()), id: \.offset) { _, person in
        PersonCircle(person, size: size).overlay { Circle().strokeBorder(.white.opacity(0.9), lineWidth: 1.5) }
      }
      if people.count > most {
        Text(verbatim: "+\(people.count - most)").font(.caption.weight(.semibold)).padding(.leading, size * 0.43)
      }
    }
    .accessibilityElement()
    .accessibilityLabel(people.map(\.name).formatted(.list(type: .and, width: .narrow).locale(tr.locale.locale)))
  }
}

/// The top of a page about one thing: its picture, which stretches when pulled and drifts when pushed, and what it is called.
public struct HeroHeader<Content: View>: View {
  private let grid: TimelineModel
  private let cover: RowKey?
  private let color: UInt32
  private let height: CGFloat
  /// The navigation bar's bottom edge, from the top of the screen: the words fade out before they reach it (`HeroLayout`).
  private let bar: CGFloat
  /// Told the words' height, for the page to make the cover tall enough for them (`HeroLayout.height`).
  private let words: Binding<CGFloat>?
  private let content: Content

  public init(
    _ grid: TimelineModel, cover: RowKey?, color: UInt32, height: CGFloat, bar: CGFloat = 0, words: Binding<CGFloat>? = nil,
    @ViewBuilder content: () -> Content
  ) {
    self.grid = grid
    self.cover = cover
    self.color = color
    self.height = height
    self.bar = bar
    self.words = words
    self.content = content()
  }

  public var body: some View {
    let y = CGFloat(grid.shownY)
    PhotoCover(grid.thumbs, cover, color: color, .large)
      .frame(height: height + max(0, -y))
      .offset(y: max(0, y) * Approved.Hero.parallax)
      .frame(height: height + max(0, -y))
      .clipped()
      .overlay {
        LinearGradient(
          stops: [
            .init(color: .black.opacity(0.3), location: 0), .init(color: .clear, location: 0.3), .init(color: .clear, location: 0.5),
            .init(color: captionShade(color).opacity(0.92), location: 1),
          ],
          startPoint: .top, endPoint: .bottom
        )
      }
      .overlay(alignment: .bottomLeading) {
        content.foregroundStyle(.white)
          .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { words?.wrappedValue = $0 }
          .padding(HeroLayout.inset)
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
          // Nothing of them above the bar's edge, which moves down the cover as it scrolls up under the bar; they fade out
          // just below it, so no word stands under the bar's buttons.
          .mask(alignment: .top) {
            VStack(spacing: 0) {
              Color.clear.frame(height: HeroLayout.cut(bar: bar, scrolled: y))
              LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: HeroLayout.fade)
              Color.black
            }
          }
      }
      .offset(y: -max(0, y))
      .allowsHitTesting(false)
  }
}
#endif
