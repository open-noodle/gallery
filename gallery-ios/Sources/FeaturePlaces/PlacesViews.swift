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
///
/// With `openPlace` (large and extra large), the title is the shelf's, with Map beside it; the map is a strip at the top, and
/// under it the places in the Places page's order, as many as fit: each its cover, its name and how many photos, opening its
/// photos as the Places page does.
public struct PlacesMapWidget: View {
  let model: PlacesModel
  let openMap: () -> Void
  let openPlaces: () -> Void
  let openPlace: ((String) -> Void)?
  @State private var map: MapModel
  @State private var control = MapControl()
  /// The map said it drew its style: before, it cannot be framed.
  @State private var drawn = false
  @Environment(\.strings) private var strings
  @Environment(\.colorScheme) private var scheme
  @ScaledMetric(relativeTo: .subheadline) private var row: CGFloat = 46
  @ScaledMetric(relativeTo: .subheadline) private var cover: CGFloat = 34

  public init(
    _ model: PlacesModel, openMap: @escaping () -> Void, openPlaces: @escaping () -> Void, openPlace: ((String) -> Void)? = nil
  ) {
    self.model = model
    self.openMap = openMap
    self.openPlaces = openPlaces
    self.openPlace = openPlace
    _map = State(initialValue: MapModel(model.services))
  }

  public var body: some View {
    let places = model.places.value ?? []
    Group {
      if let openPlace {
        SectionWidget(strings(S.places), action: (strings(S.map), openMap), more: openPlaces) {
          GeometryReader { box in
            let fit = PlacesStrip.fit(height: box.size.height, row: row, places: places.count)
            VStack(spacing: 0) {
              mapButton(places).frame(height: fit.strip)
              VStack(spacing: 0) {
                ForEach(Array(places.prefix(fit.rows).enumerated()), id: \.element.id) { index, place in
                  if index > 0 { Divider().padding(.leading, cover + 12) }
                  placeRow(place, open: openPlace)
                }
              }
              .padding(.top, PlacesStrip.gap)
            }
          }
        }
      } else {
        SectionWidget(strings(S.places), more: openPlaces) { mapButton(places) }
      }
    }
    .accessibilityElement(children: .contain)
    .task { model.appear() }
    .task { map.appear() }
    .onDisappear { map.disappear() }
  }

  private func placeRow(_ place: Place, open: @escaping (String) -> Void) -> some View {
    Button { open(place.city) } label: {
      HStack(spacing: 12) {
        PlaceCover(services: model.services, asset: place.cover, side: cover)
        Text(place.city).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
        Spacer(minLength: 4)
        Text(place.count.formatted()).font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
        Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
      }
      .frame(height: row)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(place.city)
    .accessibilityValue(strings(S.places_photo_count, ["count": .number(place.count)]))
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("places-place")
  }

  private func mapButton(_ places: [Place]) -> some View {
    let styles = model.services.styles()
    let style = styles.isOff ? nil : styles.style(dark: model.services.options().theme.isDark(systemIsDark: scheme == .dark))
    return Button { style == nil ? openPlaces() : openMap() } label: {
      ZStack {
        Rectangle().fill(.quaternary)
        if let style {
          GeometryReader { box in
            MapCanvas(
              style: style, clusters: map.clusters, marker: { map.marker($0) }, picture: map.services.picture, control: control,
              onRest: { map.show($0, zoom: $1) },
              onStyle: {
                map.styleLoaded($0)
                drawn = true
              }
            )
            .allowsHitTesting(false)
            // Around all the photos, once they are read and the map is drawn at its size, and again at another size.
            .task(id: Framing(size: box.size, glance: map.glance, drawn: drawn)) {
              guard let glance = map.glance, box.size.width > 0, box.size.height > 0, control.isReady else { return }
              // After the map view took that size: framed before, it fits the photos to the size it had.
              try? await Task.sleep(for: .milliseconds(50))
              guard !Task.isCancelled else { return }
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

  private struct Framing: Equatable {
    let size: CGSize
    let glance: MapBounds?
    let drawn: Bool
  }
}
#endif

/// How Places shares its larger sizes (#1425): the map a strip at the top, about a third of the height (84 points at least, so
/// that a row of markers shows, and 180 at most), then as many whole rows of places as there is room for. The map takes the
/// rest, so that the last row ends at the bottom: what a row would not fill, and the rows there are no places for.
public enum PlacesStrip {
  public static let gap = 8.0
  public static let shortest = 84.0
  public static let tallest = 180.0

  public static func fit(height: Double, row: Double, places: Int) -> (strip: Double, rows: Int) {
    guard height > 0, row > 0 else { return (max(height, 0), 0) }
    let target = min(max(height * 0.3, shortest), tallest)
    let room = Int(((height - target - gap) / row).rounded(.down))
    let rows = max(0, min(room, places))
    guard rows > 0 else { return (height, 0) }
    return (height - gap - Double(rows) * row, rows)
  }
}
