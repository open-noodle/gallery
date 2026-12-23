#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// A pin with a widget of its own on the Collections page (#1425), filling its cell at any of its five sizes (`PinContent`).
/// A tile, strip or small pin is its cover with its name (and count, but on a tile) over it, and opens its page. A medium or
/// large one is a mosaic of its page's first photos with its name and count over them: a photo opens the viewer over the
/// Collections page, on that photo, swiping through the pinned page's photos; the name opens the page. Its photos are read
/// while it is seen, from where its page reads them; until then, without any, and without the server, it is its cover.
struct PinWidget: View {
  let model: LibraryModel
  let thumbs: Thumbs
  let text: String
  let size: WidgetSize
  let open: (Route) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    let route = Pins.read([text]).first
    let face = route.flatMap(model.face)
    let photos = route.flatMap(model.pinPhotos)
    let count = route.flatMap(model.pinCount)
    let content = PinContent.of(size, photos: photos?.count, isOffline: model.services.isOffline())
    Group {
      if let route, let face {
        switch content {
        case .cover: cover(route, face, count)
        case let .mosaic(shown): mosaic(route, face, count, photos ?? .empty, shown)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
    // Only a mosaic reads photos: one source per pin, kept by the model, so a redraw or a scroll back opens nothing new.
    .task(id: PinContent.most(size) > 0 ? text : nil) {
      if PinContent.most(size) > 0, let route { await model.readPhotos(route) }
    }
  }

  private func countText(_ count: Int?) -> String? {
    PinContent.showsCount(size) ? count.map { $0.formatted() } : nil
  }

  // MARK: The cover

  private func cover(_ route: Route, _ face: PinFace, _ count: Int?) -> some View {
    Button { open(route) } label: {
      Group {
        if face.cover != nil {
          PhotoCover(thumbs, face.cover, color: face.color, size == .tile || size == .strip ? .small : .large)
            .overlay { PinShade(color: face.color) }
            .overlay(alignment: .bottomLeading) { PinCaption(face.label, countText(count), size: size, onPhoto: true) }
        } else {
          // Nothing to show yet, or an empty album: its symbol, quietly, and its name.
          Color(.secondarySystemGroupedBackground)
            .overlay(alignment: size == .tile || size == .strip ? .topTrailing : .center) {
              Image(systemName: face.symbol)
                .font(size == .tile || size == .strip ? .footnote.weight(.semibold) : .title2.weight(.medium))
                .foregroundStyle(.tertiary)
                .padding(size == .tile || size == .strip ? 8 : 0)
            }
            .overlay(alignment: .bottomLeading) { PinCaption(face.label, countText(count), size: size, onPhoto: false) }
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .contentShape(.rect(cornerRadius: Corner.large))
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(face.label)
    .accessibilityValue(count.map { tr(S.items_count, ["count": .number($0)]) } ?? "")
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("pin-widget-\(PinsText.id(route))")
  }

  // MARK: The mosaic

  private func mosaic(_ route: Route, _ face: PinFace, _ count: Int?, _ photos: IndexSnapshot, _ shown: Int) -> some View {
    Group {
      if size == .large {
        WidgetTiles(count: shown, columns: 3, rows: 3, spacing: 2, aspect: 1, stretch: true) { i, _ in
          photo(route, face, photos, i, .small)
        }
      } else {
        // Medium: the first large in the first half; the others share the second, two by two (`TileFit`). Alone, it is all.
        let beside = PinContent.mediumBeside(shown)
        HStack(spacing: 2) {
          photo(route, face, photos, 0, .large).frame(maxWidth: .infinity, maxHeight: .infinity)
          if beside > 0 {
            WidgetTiles(count: beside, columns: 2, rows: 2, spacing: 2, aspect: 1, stretch: true) { i, _ in
              photo(route, face, photos, i + 1, .small)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
          }
        }
      }
    }
    .overlay {
      LinearGradient(stops: [.init(color: .clear, location: 0.5), .init(color: .black.opacity(0.6), location: 1)], startPoint: .top, endPoint: .bottom)
        .allowsHitTesting(false)
    }
    .overlay(alignment: .bottomLeading) {
      Button { open(route) } label: {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
          Text(face.label).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(1)
          if let count { Text(count.formatted()).font(.footnote.weight(.medium)).opacity(0.85).monospacedDigit() }
          Image(systemName: "chevron.forward").font(.caption.weight(.bold)).flipsForRightToLeftLayoutDirection(true)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12).padding(.top, 8).padding(.bottom, 10)
        .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(face.label)
      .accessibilityValue(count.map { tr(S.items_count, ["count": .number($0)]) } ?? "")
      .accessibilityHint(tr(S.view_all))
      .accessibilityAddTraits([.isHeader, .isButton])
      .accessibilityIdentifier("pin-widget-\(PinsText.id(route))")
    }
    .background(Color(.secondarySystemGroupedBackground))
    .accessibilityElement(children: .contain)
  }

  /// One of the mosaic's photos: it opens the viewer there.
  private func photo(_ route: Route, _ face: PinFace, _ photos: IndexSnapshot, _ i: Int, _ picture: Covers.Size) -> some View {
    Button { model.services.openPhoto(route, photos, i) } label: {
      PhotoCover(thumbs, photos.key(i), color: photos.colors[i] & 0xFF_FFFF, picture)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .contentShape(.rect)
    }
    .buttonStyle(PressStyle())
    .accessibilityLabel(tr(S.memories_photo_of, ["index": .number(i + 1), "count": .number(photos.count)]))
    .accessibilityIdentifier("pin-photo-\(i)")
  }
}

/// The darkening under a pin's name, toward the bottom of its cover.
private struct PinShade: View {
  let color: UInt32
  var body: some View {
    let dark = captionShade(color == 0 ? 0x333333 : color)
    LinearGradient(
      stops: [.init(color: .clear, location: 0.25), .init(color: dark.opacity(0.62), location: 0.72), .init(color: dark.opacity(0.94), location: 1)],
      startPoint: .top, endPoint: .bottom)
  }
}

/// A pin's name, and its count where there is room, sized to its widget: a tile has one short line.
private struct PinCaption: View {
  let title: String
  let sub: String?
  let size: WidgetSize
  let onPhoto: Bool

  init(_ title: String, _ sub: String?, size: WidgetSize, onPhoto: Bool) {
    self.title = title
    self.sub = sub
    self.size = size
    self.onPhoto = onPhoto
  }

  var body: some View {
    let small = size == .tile || size == .strip
    VStack(alignment: .leading, spacing: 0) {
      Text(title)
        .font(size == .tile ? .caption.weight(.bold) : small ? .footnote.weight(.bold) : .subheadline.weight(.bold))
        .kerning(-0.2).lineLimit(size == .small ? 2 : 1).minimumScaleFactor(0.8)
      if let sub {
        Text(sub).font(small ? .caption2.weight(.medium) : .footnote.weight(.medium)).opacity(0.85).lineLimit(1).monospacedDigit()
      }
    }
    .foregroundStyle(onPhoto ? AnyShapeStyle(.white) : AnyShapeStyle(.primary))
    .padding(.horizontal, small ? 8 : 12).padding(.bottom, small ? 6 : 10)
  }
}
#endif
