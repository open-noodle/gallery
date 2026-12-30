#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Every photo where it was taken, with those in sight listed below the map, or beside it where there is room. The
/// host gives it a navigation stack and the list of photos (`MapTimeline` in a timeline of its own).
public struct MapPage: View {
  @Bindable var model: MapModel
  let whereabouts: (any Whereabouts)?
  let at: Coordinate?
  let photos: (MapBounds) -> AnyView
  @State private var control = MapControl()
  /// Where the map was before its search moved it, and its zoom.
  @State private var before: (Coordinate, Double)?
  @State private var settings = false
  @State private var expanded = false
  @State private var asking: LocateStep?
  @State private var busy = false
  @State private var placed = false
  @State private var credits: [MapCredit] = []
  @State private var crediting = false
  /// The most the bars took at the bottom, and the height of the page they were on: turned, it is another page.
  @State private var bars: (most: CGFloat, page: CGFloat) = (0, 0)
  @Environment(\.strings) private var strings
  @Environment(\.colorScheme) private var scheme
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
  @Environment(\.motionPolicy) private var motion
  @Environment(\.openURL) private var openURL

  /// `at`: open there, street close (`MapUtils.mapZoomToAssetLevel`); else where most of the viewer's photos are.
  public init(_ model: MapModel, whereabouts: (any Whereabouts)?, at: Coordinate? = nil, photos: @escaping (MapBounds) -> AnyView) {
    self.model = model
    self.whereabouts = whereabouts
    self.at = at
    self.photos = photos
  }

  static let atZoom = 12.0

  public var body: some View {
    Group {
      if model.styles.isOff {
        ContentUnavailableView(strings(S.map_turned_off), systemImage: "map")
      } else {
        GeometryReader { whole in
          GeometryReader { space in page(space, keyboard: whole.safeAreaInsets.bottom) }
            // The keyboard lies over the page: it neither moves the map nor lifts the sheet.
            .ignoresSafeArea(.keyboard)
        }
      }
    }
    .navigationTitle(strings(S.map))
    // A large title folds as the photos scroll, which makes the page taller, the panel's peek with it, and moves the map.
    .inlineTitle()
    .toolbar {
      ToolbarItemGroup(placement: .topBarTrailing) {
        if !model.styles.isOff {
          Button(model.showsList ? strings(S.map) : strings(S.list), systemImage: model.showsList ? "map" : "list.bullet") {
            model.showsList.toggle()
          }
          Button(strings(S.map_settings), systemImage: "slider.horizontal.3") { settings = true }
        }
      }
    }
    .sheet(isPresented: $settings) {
      MapSettingsSheet(model: model).environment(\.strings, strings)
    }
    .confirmationDialog(strings(S.info), isPresented: $crediting, titleVisibility: .visible) {
      ForEach(credits, id: \.self) { credit in
        if let url = credit.url { Button(credit.name) { openURL(url) } }
      }
      Button(strings(S.close), role: .cancel) {}
    } message: {
      Text(credits.map(\.name).joined(separator: "\n"))
    }
    .alert(alertTitle, isPresented: Binding { asking != nil && asking != .ask } set: { if !$0 { asking = nil } }) {
      Button(strings(S.cancel), role: .cancel) { asking = nil }
      Button(strings(S.map_location_open_settings)) {
        asking = nil
        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
      }
    } message: {
      // As on Android, without its background paragraph: iOS never gives this app the location in the background.
      Text(asking == .turnOn
        ? strings(S.map_location_disclosure_content) + "\n\n" + strings(S.map_location_disclosure_services_off)
        : strings(S.map_location_disclosure_content))
    }
    .onAppear {
      if voiceOver { model.showsList = true }
      model.appear()
      model.cover(false)
    }
    .onDisappear { model.cover(true) }
  }

  @ViewBuilder private func page(_ space: GeometryProxy, keyboard: CGFloat) -> some View {
    let below = space.safeAreaInsets.bottom, whole = space.size.height + below
    let room = MapRoom(
      height: space.size.height, below: below, bars: abs(bars.page - whole) < 1 ? max(bars.most, below) : below, keyboard: keyboard,
      isSearching: model.isSearching)
    Group {
      if width == .regular && space.size.width >= 700 {
        HStack(spacing: 0) {
          surface(inset: 0, over: room.field)
          Divider()
          panel.frame(width: min(max(space.size.width * 0.42, 320), 420))
        }
      } else {
        ZStack(alignment: .bottom) {
          // The map keeps the room of the panel as it peeks: pulled up, it lies over the map, which stays where it was, and
          // so do the photos listed.
          surface(inset: room.peek, over: room.buttons)
          panel.frame(height: room.sheet(expanded: expanded)).background(.background, in: .rect(cornerRadius: Corner.medium)).shadow(radius: 3)
        }
      }
    }
    .onChange(of: [room.bars, whole], initial: true) { _, now in bars = (now[0], now[1]) }
  }

  private var alertTitle: String {
    strings(S.map_location_disclosure_title)
  }

  // MARK: the map

  /// `inset`: what of the map is covered at the bottom; `over`: how high what lies on it stands.
  @ViewBuilder private func surface(inset: CGFloat, over: CGFloat) -> some View {
    ZStack {
      if let style = model.styles.style(dark: model.options.theme.isDark(systemIsDark: scheme == .dark)) {
        MapCanvas(
          style: style, clusters: model.clusters, marker: { model.marker($0) }, picture: model.services.picture, control: control,
          start: nil, startAt: at.map { ($0, Self.atZoom) }, bottomInset: inset,
          onRest: { model.show($0, zoom: $1) },
          onTap: { cluster in if let bounds = model.tapped(cluster) { control.show(bounds, animated: !motion.reduced) } },
          onStyle: { model.styleLoaded($0) }, onCredits: { credits = $0 }
        )
        .ignoresSafeArea(edges: width == .regular ? [.bottom] : [.bottom, .horizontal])
        .accessibilityHidden(model.showsList)
        .opacity(model.showsList ? 0 : 1)
        .accessibilityAction(named: strings(S.map_zoom_in)) { control.zoom(by: 1) }
        .accessibilityAction(named: strings(S.map_zoom_out)) { control.zoom(by: -1) }
      } else {
        Color(uiColor: .secondarySystemBackground).ignoresSafeArea()
      }
      if model.showsList { PlacesInSight(model: model, control: control).padding(.bottom, over) }
      VStack {
        if let note = model.note {
          Text(note).font(.callout).multilineTextAlignment(.center).padding(.horizontal, 14).padding(.vertical, 8)
            .background(.regularMaterial, in: .capsule).padding(.top, 8).padding(.horizontal)
            .accessibilityAddTraits(.updatesFrequently)
        }
        if model.offersEverywhere {
          Button(strings(S.search_everywhere), systemImage: "magnifyingglass") { model.hooks.searchEverywhere?(model.search) }
            .button(.secondary).accessibilityIdentifier("map-search-everywhere")
        }
        Spacer()
        if !model.showsList { buttons.padding(.bottom, over + 12) }
      }
      if !credits.isEmpty && !model.showsList && model.ground == .shown {
        Button { crediting = true } label: { Image(systemName: "info.circle") }
          .buttonStyle(.plain).padding(8).background(.regularMaterial, in: .circle)
          .accessibilityLabel(strings(S.info)).accessibilityIdentifier("map-credits")
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
          .padding(.leading, 12).padding(.bottom, over + 12)
      }
    }
    .onChange(of: model.index?.markers.count) { _, _ in placeOnce() }
    .onChange(of: model.aim?.number) { _, _ in
      switch model.aim?.at {
      case let .found(bounds):
        if before == nil { before = control.position }
        control.show(bounds, animated: !motion.reduced)
      case .back:
        if let (place, zoom) = before { control.move(to: place, zoom: zoom, animated: !motion.reduced) }
        before = nil
      case nil: break
      }
    }
  }

  /// Where it starts, once: then where it is stays the user's.
  private func placeOnce() {
    guard !placed, at == nil, control.isReady else { return }
    placed = true
    if let home = model.home { control.move(to: home, zoom: 6, animated: false) }
  }

  private var buttons: some View {
    VStack(spacing: 10) {
      round("plus", strings(S.map_zoom_in)) { control.zoom(by: 1, animated: !motion.reduced) }
      round("minus", strings(S.map_zoom_out)) { control.zoom(by: -1, animated: !motion.reduced) }
      if whereabouts != nil { round("location", strings(S.map_my_location)) { locate() }.disabled(busy) }
    }
    .frame(maxWidth: .infinity, alignment: .trailing)
    .padding(.horizontal, 14)
  }

  private func round(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Image(systemName: symbol).font(.body.weight(.semibold))
    }
    .photoButton()
    .controlSize(.large)
    // Large enough to read, small enough to leave the map in sight; the list and the actions carry the rest.
    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    .accessibilityLabel(label)
    .hoverEffect()
  }

  /// Nothing is asked before the tap; the phone's place only moves the map.
  private func locate() {
    guard let whereabouts, !busy else { return }
    busy = true
    Task {
      defer { busy = false }
      let step = locateStep(servicesOn: await whereabouts.servicesOn, access: whereabouts.access)
      switch step {
      case .turnOn, .explainAndOpenSettings:
        asking = step
        return
      case .ask:
        guard await whereabouts.ask() else { return }
      case .locate: break
      }
      guard let here = await whereabouts.now() else {
        model.services.toasts.say(strings(S.map_cannot_get_user_location))
        return
      }
      control.showUser(true)
      control.move(to: here, zoom: Self.atZoom, animated: !motion.reduced)
    }
  }

  // MARK: the photos in sight

  private var panel: some View {
    VStack(spacing: 0) {
      // Pulled by its handle and its title only: a drag on the photos scrolls them.
      VStack(spacing: 0) {
        if width != .regular {
          Capsule().fill(.secondary.opacity(0.5)).frame(width: 36, height: 5).padding(.top, 8)
            .accessibilityHidden(true)
        }
        Text(model.areaCount.map { strings(S.map_assets_in_bounds, ["count": .number($0)]) } ?? " ")
          .font(.title3.weight(.semibold)).lineLimit(2).frame(maxWidth: .infinity, alignment: .leading)
          .padding(.horizontal, 20).padding(.vertical, 10)
          .accessibilityAddTraits(.isHeader)
      }
      .contentShape(.rect)
      .gesture(width == .regular ? nil : DragGesture(minimumDistance: 12).onEnded { drag in
        let up = drag.translation.height < -24, down = drag.translation.height > 24
        if up != down { withAnimation(motion.move(Motion.gentle)) { expanded = up } }
      })
      // Kept while the map moves, even over nothing: taken away and back, the grid is made again, and flashes.
      if let area = model.area {
        photos(area).frame(maxWidth: .infinity, maxHeight: .infinity)
      } else {
        Spacer(minLength: 0)
      }
    }
    .accessibilityAction(named: expanded ? strings(S.map) : strings(S.list)) {
      withAnimation(motion.move(Motion.gentle)) { expanded.toggle() }
    }
  }
}

/// The places in sight as a list: what VoiceOver users get instead of a map, and anyone who asks. A row shows its photos.
struct PlacesInSight: View {
  let model: MapModel
  let control: MapControl
  @Environment(\.strings) private var strings
  @Environment(\.motionPolicy) private var motion

  var body: some View {
    let groups = model.groups
    if groups.isEmpty {
      ContentUnavailableView(strings(model.places?.isEmpty == true ? S.search_mode_places_none : S.map_no_photos), systemImage: "mappin.slash")
        .background(Color(uiColor: .systemBackground))
    } else {
      List(groups) { group in
        Button {
          control.show(group.bounds, animated: !motion.reduced)
        } label: {
          LabeledContent {
            Text(group.count.formatted())
          } label: {
            Text(name(group))
          }
        }
        .accessibilityLabel(name(group) + ", " + strings(S.items_count, ["count": .number(group.count)]))
      }
      .listStyle(.plain)
    }
  }

  private func name(_ g: PlaceGroup) -> String {
    switch (g.city, g.country.map { CountryNames.shown($0, in: strings.locale.locale) }) {
    case let (city?, country?): city + ", " + country
    case let (city?, nil): city
    case let (nil, country?): country
    default: strings(S.map_marker_with_image)
    }
  }
}

/// Options, in Flutter's order: theme, favorites, archived, partners, then a time within or a range.
struct MapSettingsSheet: View {
  @Bindable var model: MapModel
  @Environment(\.strings) private var strings
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      Form {
        Section(strings(S.map_settings_theme_settings)) {
          Toggle(strings(S.theme_setting_system_theme_switch), isOn: binding({ $0.theme == .system }) { o, on in
            o.theme = on ? .system : .light
          })
          if model.options.theme != .system {
            Toggle(strings(S.map_settings_dark_mode), isOn: binding({ $0.theme == .dark }) { o, on in o.theme = on ? .dark : .light })
          }
        }
        Section {
          Toggle(strings(S.map_settings_only_show_favorites), isOn: binding(\.onlyFavorites) { $0.onlyFavorites = $1 })
          Toggle(strings(S.map_settings_include_show_archived), isOn: binding(\.includeArchived) { $0.includeArchived = $1 })
          Toggle(strings(S.map_settings_include_show_partners), isOn: binding(\.withPartners) { $0.withPartners = $1 })
        }
        Section(strings(S.date_range)) { range }
      }
      .pageColor()
      .navigationTitle(strings(S.map_settings))
      .inlineTitle()
      .toolbar { ConfirmButton { dismiss() } }
    }
    .presentationDetents([.medium, .large])
  }

  @State private var custom: Bool?

  @ViewBuilder private var range: some View {
    let isCustom = custom ?? model.options.hasCustomRange
    if isCustom {
      day(S.date_after, \.from, end: false)
      day(S.date_before, \.to, end: true)
      Button(strings(S.remove_custom_date_range)) { switchRange(false) }
    } else {
      Picker(strings(S.date_range), selection: binding(\.relativeDays) { $0.relativeDays = $1 }) {
        ForEach(MapOptions.relativeChoices(now: Date()), id: \.days) { Text(label($0)).tag($0.days) }
      }
      Button(strings(S.use_custom_date_range)) { switchRange(true) }
    }
  }

  /// Switching either way clears both, as Flutter does.
  private func switchRange(_ on: Bool) {
    custom = on
    model.choose { o in
      o.relativeDays = 0
      o.from = nil
      o.to = nil
    }
  }

  private func label(_ c: RelativeChoice) -> String {
    switch c.kind {
    case .all: strings(S.all)
    case .day: strings(S.map_settings_date_range_option_day)
    case .days: strings(S.map_settings_date_range_option_days, ["days": .number(c.days)])
    case .year: strings(S.map_settings_date_range_option_year)
    case let .years(n): strings(S.map_settings_date_range_option_years, ["years": .number(n)])
    }
  }

  /// A day of the device's calendar; "before" takes all of it. Not before 1970 and not after today.
  @ViewBuilder private func day(_ title: StringKey, _ path: WritableKeyPath<MapOptions, Int64?>, end: Bool) -> some View {
    let value = model.options[keyPath: path]
    LabeledContent(strings(title)) {
      HStack {
        if let value {
          DatePicker(
            strings(title), selection: Binding { Date(timeIntervalSince1970: Double(value) / 1000) } set: { set(path, $0, end: end) },
            in: Date(timeIntervalSince1970: 0)...Date(), displayedComponents: .date
          )
          .labelsHidden()
          Button(strings(S.clear_value), systemImage: "xmark.circle.fill") { model.choose { $0[keyPath: path] = nil } }
            .labelStyle(.iconOnly).foregroundStyle(.secondary).buttonStyle(.plain)
        } else {
          Button(strings(S.not_set)) { set(path, Date(), end: end) }
        }
      }
    }
  }

  private func set(_ path: WritableKeyPath<MapOptions, Int64?>, _ date: Date, end: Bool) {
    let calendar = Calendar.current
    let start = calendar.startOfDay(for: date)
    let edge = end ? (calendar.date(byAdding: .day, value: 1, to: start) ?? start).addingTimeInterval(-0.001) : start
    model.choose { $0[keyPath: path] = Int64(edge.timeIntervalSince1970 * 1000) }
  }

  private func binding<T>(_ get: KeyPath<MapOptions, T>, _ set: @escaping (inout MapOptions, T) -> Void) -> Binding<T> {
    Binding { model.options[keyPath: get] } set: { value in model.choose { set(&$0, value) } }
  }

  private func binding(_ test: @escaping (MapOptions) -> Bool, _ set: @escaping (inout MapOptions, Bool) -> Void) -> Binding<Bool> {
    Binding { test(model.options) } set: { value in model.choose { set(&$0, value) } }
  }
}
#endif
