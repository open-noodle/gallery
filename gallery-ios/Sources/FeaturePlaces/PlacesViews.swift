#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// A photo's small picture, square; a plain square until it came. Its words are its row's.
struct PlaceCover: View {
  let services: PlacesServices
  let asset: RemoteId
  let side: CGFloat
  @State private var picture: CGImage?
  @Environment(\.displayScale) private var scale

  var body: some View {
    ZStack {
      Rectangle().fill(.quaternary)
      if let picture {
        Image(decorative: picture, scale: 1).resizable().scaledToFill()
      } else {
        Image(systemName: "mappin.and.ellipse").foregroundStyle(.secondary)
      }
    }
    .frame(width: side, height: side)
    .clipShape(.rect(cornerRadius: Corner.small))
    .accessibilityHidden(true)
    .task(id: asset) { picture = await services.picture(asset, Int(side * scale)) }
  }
}

/// The viewer's cities, with a search and the way to the map. The host gives it a navigation stack.
public struct PlacesPage: View {
  @Bindable var model: PlacesModel
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 56

  public init(_ model: PlacesModel) { self.model = model }

  public var body: some View {
    content
      .navigationTitle(strings(S.places))
      // Search is the shell's field at the bottom, which drives what the list shows.
      .task { model.appear() }
      .onDisappear { model.disappear() }
  }

  @ViewBuilder private var content: some View {
    switch model.places {
    case .loading:
      ProgressView().accessibilityLabel(strings(S.loading))
    case .failed:
      ContentUnavailableView {
        Label(strings(S.failed_to_load_assets), systemImage: "exclamationmark.triangle")
      } actions: {
        Button(strings(S.retry)) { model.retry() }.button(.secondary)
      }
    case let .ready(all):
      if all.isEmpty {
        List {
          mapRow
          ContentUnavailableView(strings(S.no_places), systemImage: "mappin.slash", description: Text(strings(S.places_empty_description)))
            .listRowSeparator(.hidden)
        }
      } else {
        List {
          if model.search.isEmpty { mapRow }
          let shown = model.shown
          if shown.isEmpty {
            ContentUnavailableView(strings(S.no_places), systemImage: "magnifyingglass").listRowSeparator(.hidden)
          }
          ForEach(shown) { place in
            Button { model.hooks.openPlace?(place.city) } label: {
              HStack(spacing: 14) {
                PlaceCover(services: model.services, asset: place.cover, side: side)
                VStack(alignment: .leading, spacing: 1) {
                  Text(place.city).font(.body).foregroundStyle(.primary).multilineTextAlignment(.leading)
                  // While searching, the country a city may have been found by.
                  if model.isSearching, let country = place.country {
                    Text(country).font(.footnote).foregroundStyle(.secondary)
                  }
                }
                Spacer(minLength: 0)
              }
              .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(.isButton)
            // Nothing above the first row to separate it from, unless the map row is.
            .listRowSeparator(place.id == shown.first?.id && !showsMapRow ? .hidden : .automatic, edges: .top)
          }
        }
        .listStyle(.plain)
        .scrollDismissesKeyboard(.interactively)
        .listSearching(model.isSearching)
      }
    }
  }

  /// The map row is listed: not while searching, and only with a map to open.
  private var showsMapRow: Bool { model.search.isEmpty && model.hooks.openMap != nil && !model.services.styles().isOff }

  /// The map is a page of its own: tiles are only fetched when somebody opens it.
  @ViewBuilder private var mapRow: some View {
    if let open = model.hooks.openMap, !model.services.styles().isOff {
      Button { open(nil) } label: {
        Label(strings(S.map), systemImage: "map").font(.headline).frame(maxWidth: .infinity, alignment: .leading)
          .padding(.vertical, 8)
      }
    }
  }
}

/// One city's photos: the host's timeline of `PlaceTimeline`, under the city's name.
public struct PlacePage<Photos: View>: View {
  let model: PlacesModel
  let city: String
  let photos: Photos
  @State private var at: Coordinate?
  @Environment(\.strings) private var strings

  public init(_ model: PlacesModel, city: String, @ViewBuilder photos: () -> Photos) {
    self.model = model
    self.city = city
    self.photos = photos()
  }

  public var body: some View {
    photos
      .navigationTitle(city)
      .toolbar {
        if let open = model.hooks.openMap, !model.services.styles().isOff {
          ToolbarItem(placement: .topBarTrailing) {
            Button(strings(S.view_in_map), systemImage: "map") { open(at) }
          }
        }
      }
      .task(id: city) {
        // The newest photo of the city is where the map opens.
        guard let cover = model.places.value?.first(where: { $0.city == city })?.cover else { return }
        at = try? await model.services.library.location(of: cover)
      }
  }
}

/// The Library's way to places: a few covers and how many places there are.
public struct PlacesShelf: View {
  let model: PlacesModel
  let open: () -> Void
  /// Without it, under a shelf title of the Library's.
  let isLabelled: Bool
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 64

  public init(_ model: PlacesModel, isLabelled: Bool = true, open: @escaping () -> Void) {
    self.model = model
    self.open = open
    self.isLabelled = isLabelled
  }

  public var body: some View {
    let places = model.places.value ?? []
    Button(action: open) {
      VStack(alignment: .leading, spacing: 8) {
        if isLabelled { Label(strings(S.places), systemImage: "map").font(.headline) }
        if !places.isEmpty {
          // As many as fit: four tiles that grow with the text are wider than the screen at the largest sizes, and pushed all of
          // Collections off its left edge.
          ViewThatFits(in: .horizontal) {
            ForEach([4, 3, 2, 1], id: \.self) { count in
              HStack(spacing: 6) {
                ForEach(places.prefix(count)) { PlaceCover(services: model.services, asset: $0.cover, side: side) }
              }
            }
          }
          Text(strings(S.places_count, ["count": .number(places.count)])).font(.subheadline).foregroundStyle(.secondary)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .task { model.appear() }
  }
}

/// Places on the Collections page at a size that is cells of its grid (#1425), in the shelf's look: its title, opening the list
/// of places, then the map of the viewer's photos as the Map page shows them (the same clusters and pictures, by the Map page's
/// options), framed around all of them, as large as the size, opening the map. A still picture of it: it does not move under a
/// finger. Where there is no map (the server turned it off, or gave no style), the places' symbol, opening the list of places.
public struct PlacesMapWidget: View {
  let model: PlacesModel
  let openMap: () -> Void
  let openPlaces: () -> Void
  @State private var map: MapModel
  @State private var control = MapControl()
  @Environment(\.strings) private var strings
  @Environment(\.colorScheme) private var scheme

  public init(_ model: PlacesModel, openMap: @escaping () -> Void, openPlaces: @escaping () -> Void) {
    self.model = model
    self.openMap = openMap
    self.openPlaces = openPlaces
    _map = State(initialValue: MapModel(model.services))
  }

  public var body: some View {
    let styles = model.services.styles()
    let style = styles.isOff ? nil : styles.style(dark: model.services.options().theme.isDark(systemIsDark: scheme == .dark))
    let places = model.places.value ?? []
    SectionWidget(strings(S.places), more: openPlaces) {
      Button { style == nil ? openPlaces() : openMap() } label: {
        ZStack {
          Rectangle().fill(.quaternary)
          if let style {
            GeometryReader { box in
              MapCanvas(
                style: style, clusters: map.clusters, marker: { map.marker($0) }, picture: map.services.picture, control: control,
                onRest: { map.show($0, zoom: $1) }, onStyle: { map.styleLoaded($0) }
              )
              .allowsHitTesting(false)
              // Around all the photos, once they are read and the map has its size, and again at another size.
              .task(id: Framing(size: box.size, glance: map.glance)) {
                guard let glance = map.glance, box.size.width > 0, box.size.height > 0, control.isReady else { return }
                control.show(glance, animated: false)
              }
            }
          } else {
            Image(systemName: "map").font(.title2.weight(.medium)).foregroundStyle(.tertiary)
          }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
        .contentShape(.rect(cornerRadius: Corner.large))
      }
      .buttonStyle(PressStyle())
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(style == nil ? strings(S.places) : strings(S.map))
      .accessibilityValue(
        style == nil
          ? (places.isEmpty ? "" : strings(S.places_count, ["count": .number(places.count)])) : (map.photosInSight ?? "")
      )
      .accessibilityAddTraits(.isButton)
      .accessibilityIdentifier("places-widget")
    }
    .accessibilityElement(children: .contain)
    .task { model.appear() }
    .task { map.appear() }
    .onDisappear { map.disappear() }
  }

  private struct Framing: Equatable {
    let size: CGSize
    let glance: MapBounds?
  }
}
/// Places on the Collections page at large and extra large (#1425): no map. The shelf's title, opening the list of places,
/// with Map beside it, then the places as square cards in rows that fill the widget (`PlacesCards`), the newest places first,
/// running sideways as the shelves do and ending with See all, which opens the list of places. A card is its cover with its
/// name and how many photos over it, opening its photos as the Places page does; VoiceOver reads each as a button, and
/// moves through them as through a shelf.
public struct PlacesCardsWidget: View {
  let model: PlacesModel
  let size: WidgetSize
  let openMap: () -> Void
  let openPlaces: () -> Void
  let openPlace: (String) -> Void
  @Environment(\.strings) private var strings

  public init(
    _ model: PlacesModel, size: WidgetSize, openMap: @escaping () -> Void, openPlaces: @escaping () -> Void,
    openPlace: @escaping (String) -> Void
  ) {
    self.model = model
    self.size = size
    self.openMap = openMap
    self.openPlaces = openPlaces
    self.openPlace = openPlace
  }

  public var body: some View {
    let places = PlacesCards.newestFirst(model.places.value ?? [])
    // Map beside the title wherever there is a map to open.
    let map = model.services.styles().isOff ? nil : (strings(S.map), openMap)
    SectionWidget(strings(S.places), action: map, more: openPlaces) {
      if places.isEmpty {
        Image(systemName: "mappin.and.ellipse").font(.title2.weight(.medium)).foregroundStyle(.tertiary)
          .frame(maxWidth: .infinity, maxHeight: .infinity)
          .accessibilityHidden(true)
      } else {
        GeometryReader { box in
          let rows = PlacesCards.rows(size, height: box.size.height)
          let side = PlacesCards.side(rows: rows, height: box.size.height)
          ScrollView(.horizontal, showsIndicators: false) {
            LazyHGrid(rows: Array(repeating: GridItem(.fixed(side), spacing: PlacesCards.gap), count: rows), spacing: PlacesCards.gap) {
              ForEach(places.prefix(PlacesCards.most(rows: rows))) { place in
                PlaceCard(services: model.services, place: place, side: side) { openPlace(place.city) }
              }
              seeAll(side)
            }
          }
          .accessibilityIdentifier("places-cards")
        }
      }
    }
    .accessibilityElement(children: .contain)
    .task { model.appear() }
  }

  private func seeAll(_ side: CGFloat) -> some View {
    Button(action: openPlaces) {
      VStack(spacing: 8) {
        Image(systemName: "chevron.forward").font(.body.weight(.semibold)).flipsForRightToLeftLayoutDirection(true)
          .frame(width: 40, height: 40).background(.quaternary, in: .circle)
        Text(strings(S.places_see_all)).font(.subheadline.weight(.semibold)).lineLimit(2).multilineTextAlignment(.center)
      }
      .foregroundStyle(.primary)
      .padding(8)
      .frame(width: side, height: side)
      .background(.quaternary.opacity(0.5), in: .rect(cornerRadius: ShelfTile<EmptyView>.corner(width: side, height: side), style: .continuous))
      .contentShape(.rect)
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(strings(S.places_see_all))
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("places-see-all")
  }
}

/// A place as a card: its newest photo filling a square, darkened toward the bottom, with its name and how many photos over it,
/// as the Collections page's captioned covers are.
struct PlaceCard: View {
  let services: PlacesServices
  let place: Place
  let side: CGFloat
  let open: () -> Void
  @State private var picture: CGImage?
  @Environment(\.displayScale) private var scale
  @Environment(\.strings) private var strings

  var body: some View {
    let count = strings(S.places_photo_count, ["count": .number(place.count)])
    Button(action: open) {
      ZStack(alignment: .bottomLeading) {
        Rectangle().fill(.quaternary)
        if let picture {
          Image(decorative: picture, scale: 1).resizable().scaledToFill().frame(width: side, height: side).clipped()
        }
        LinearGradient(
          stops: [.init(color: .clear, location: 0.3), .init(color: Self.shade.opacity(0.62), location: 0.72), .init(color: Self.shade.opacity(0.94), location: 1)],
          startPoint: .top, endPoint: .bottom)
        VStack(alignment: .leading, spacing: 0) {
          Text(place.city).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(2).minimumScaleFactor(0.8)
          Text(count).font(.footnote.weight(.medium)).opacity(0.85).lineLimit(1)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10).padding(.bottom, 9)
      }
      .frame(width: side, height: side)
      .clipShape(.rect(cornerRadius: ShelfTile<EmptyView>.corner(width: side, height: side), style: .continuous))
      .contentShape(.rect)
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(place.city)
    .accessibilityValue(count)
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("places-card")
    .task(id: place.cover) { picture = await services.picture(place.cover, Int(side * scale)) }
  }

  /// The captions' shade where a photo's color is not known (`captionShade` of a gray).
  static let shade = Color(white: 0.2)
}
#endif
