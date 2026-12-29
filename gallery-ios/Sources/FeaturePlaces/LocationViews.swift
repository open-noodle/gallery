#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

extension LocationEdits {
  /// From the viewer's details or a selection: the place section's button and the selection's action call this.
  /// Only the viewer's own photos on the server are moved; `done` is told when the sheet closes.
  public func edit(_ rows: [ViewerRow], done: @escaping @MainActor () -> Void = {}) {
    let assets = movable(rows)
    guard !assets.isEmpty, let present = hooks.present else { return }
    Task {
      let start = await start(assets)
      present(AnyView(
        // The sheet holds the edits while it is up; they live as long as the account does.
        LocationSheet(edits: self, assets: assets, start: start) {
          self.hooks.dismiss?()
          done()
        }
        .environment(\.strings, services.strings)))
    }
  }
}

extension LocationEdits {
  /// The viewer's place section (`location_details.widget.dart`): where the photo was taken, the way to the map and to the
  /// chosen maps app, and for its owner the pencil, or "Add a location" where it has none. The host registers it as the viewer's section
  /// `place`, order 100. No map is drawn here, so opening a photo's details fetches no tiles.
  public func section(_ row: ViewerRow, _ facts: PhotoDetails?) -> AnyView {
    AnyView(LocationSection(edits: self, row: row, facts: facts).environment(\.strings, services.strings))
  }
}

struct LocationSection: View {
  let edits: LocationEdits
  let row: ViewerRow
  let facts: PhotoDetails?
  @Environment(\.strings) private var strings

  var body: some View {
    let at = facts.flatMap { f in f.latitude.flatMap { lat in f.longitude.map { Coordinate(latitude: lat, longitude: $0) } } }
    let mine = !edits.movable([row]).isEmpty, offline = edits.services.isOffline()
    if at != nil || mine {
      Section(strings(S.location)) {
        if let at {
          if let open = edits.hooks.openMap, !edits.services.styles().isOff {
            Button(strings(S.view_in_map), systemImage: "map") { open(at) }
          }
          MapsAppButton(app: edits.services.mapsApp(), at: at)
        }
        if mine {
          Button(strings(at == nil ? S.add_a_location : S.edit_location), systemImage: at == nil ? "mappin.and.ellipse" : "pencil") {
            edits.edit([row])
          }
          .disabled(offline)
          .accessibilityValue(offline ? strings(S.offline) : "")
          if offline { Text(strings(S.offline)).font(.footnote).foregroundStyle(.secondary) }
        }
      }
    }
  }
}

/// The way out to the maps app the user chose. It names the app, as the place goes to its maker, and only on the user's word.
private struct MapsAppButton: View {
  let app: MapsApp
  let at: Coordinate
  @Environment(\.strings) private var strings
  @Environment(\.openURL) private var openURL

  var body: some View {
    if let link = app.link(at) {
      Button(strings(app == .google ? S.open_in_google_maps : S.open_in_apple_maps), systemImage: "arrow.up.forward.app") { openURL(link) }
        .accessibilityIdentifier("open-in-maps-app")
    }
  }
}

/// Latitude and longitude, or a place chosen on the map (`location_picker.dart`). Nothing is saved while either is wrong.
struct LocationSheet: View {
  let edits: LocationEdits
  let assets: [RemoteId]
  let close: () -> Void
  @State private var latitude: CoordinateField
  @State private var longitude: CoordinateField
  @State private var busy = false
  @State private var choosing = false
  @FocusState private var focus: CoordinateField.Axis?
  @Environment(\.strings) private var strings

  init(edits: LocationEdits, assets: [RemoteId], start: Coordinate?, close: @escaping () -> Void) {
    self.edits = edits
    self.assets = assets
    self.close = close
    _latitude = State(initialValue: CoordinateField(.latitude, start?.latitude))
    _longitude = State(initialValue: CoordinateField(.longitude, start?.longitude))
  }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          Button(strings(S.location_picker_choose_on_map), systemImage: "map") { choosing = true }
            .disabled(edits.services.styles().isOff)
        }
        Section {
          field($latitude, S.latitude, S.location_picker_latitude_hint, S.location_picker_latitude_error)
          field($longitude, S.longitude, S.location_picker_longitude_hint, S.location_picker_longitude_error)
        }
        if latitude.parse(latitude.text) != nil, longitude.parse(longitude.text) != nil {
          Section {
            MapsAppButton(app: edits.services.mapsApp(), at: Coordinate(latitude: latitude.value, longitude: longitude.value))
          }
        }
      }
      .pageColor()
      .navigationTitle(strings(S.edit_location_dialog_title))
      .inlineTitle()
      .toolbar {
        CancelButton(action: close)
        ToolbarItem(placement: .confirmationAction) {
          if busy {
            ProgressView().accessibilityLabel(strings(S.loading))
          } else {
            Button(strings(S.action_common_update), role: .confirm, action: save).disabled(edits.services.isOffline())
          }
        }
      }
      .navigationDestination(isPresented: $choosing) {
        MapLocationPicker(
          edits: edits, start: Coordinate(latitude: latitude.value, longitude: longitude.value), hadPlace: latitude.value != 0
            || longitude.value != 0
        ) { picked in
          latitude.set(picked.latitude)
          longitude.set(picked.longitude)
          choosing = false
        }
      }
    }
    .interactiveDismissDisabled(busy)
  }

  private func field(
    _ value: Binding<CoordinateField>, _ title: StringKey, _ hint: StringKey, _ error: StringKey
  ) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(strings(title)).font(.subheadline.weight(.semibold)).foregroundStyle(.tint).accessibilityHidden(true)
      TextField(
        strings(title), text: Binding { value.wrappedValue.text } set: { value.wrappedValue.edit($0) },
        prompt: Text(strings(hint))
      )
      .keyboardType(.numbersAndPunctuation)
      .textInputAutocapitalization(.never)
      .autocorrectionDisabled()
      .focused($focus, equals: value.wrappedValue.axis)
      .submitLabel(value.wrappedValue.axis == .latitude ? .next : .done)
      .onSubmit {
        if value.wrappedValue.check(), value.wrappedValue.axis == .latitude { focus = .longitude } else { focus = nil }
      }
      .accessibilityLabel(strings(title))
      .accessibilityValue(value.wrappedValue.isValid ? value.wrappedValue.text : value.wrappedValue.text + ", " + strings(error))
      if !value.wrappedValue.isValid {
        Text(strings(error)).font(.footnote).foregroundStyle(.red)
      }
    }
  }

  private func save() {
    guard let at = pickedCoordinate(&latitude, &longitude) else { return }
    focus = nil
    busy = true
    Task {
      let ok = await edits.save(assets, at)
      busy = false
      if ok { close() }
    }
  }
}

/// A place chosen by tapping the map (`map_location_picker.page.dart`), with the phone's own place one tap away.
struct MapLocationPicker: View {
  let edits: LocationEdits
  let start: Coordinate
  let hadPlace: Bool
  let chosen: (Coordinate) -> Void
  @State private var pin: Coordinate
  @State private var control = MapControl()
  @State private var busy = false
  @Environment(\.strings) private var strings
  @Environment(\.colorScheme) private var scheme
  @Environment(\.motionPolicy) private var motion

  init(edits: LocationEdits, start: Coordinate, hadPlace: Bool, chosen: @escaping (Coordinate) -> Void) {
    self.edits = edits
    self.start = start
    self.hadPlace = hadPlace
    self.chosen = chosen
    _pin = State(initialValue: start)
  }

  var body: some View {
    VStack(spacing: 0) {
      ZStack(alignment: .top) {
        if let style = edits.services.styles().style(dark: edits.services.options().theme.isDark(systemIsDark: scheme == .dark)) {
          MapCanvas(
            style: style, pin: pin, control: control, startAt: (start, hadPlace ? 12 : 1),
            onPick: { pin = $0 }
          )
          .accessibilityLabel(strings(S.map_tap_to_choose))
        } else {
          Color(uiColor: .secondarySystemBackground)
          Text(strings(S.map_needs_connection)).padding()
        }
        Text(strings(S.map_tap_to_choose)).font(.callout).padding(.horizontal, 14).padding(.vertical, 8)
          .background(.regularMaterial, in: .capsule).padding(.top, 8).accessibilityHidden(true)
      }
      HStack(spacing: 12) {
        Text(CoordinateField.shown(pin.latitude) + ", " + CoordinateField.shown(pin.longitude))
          .font(.body.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
        Spacer(minLength: 0)
        if let whereabouts = edits.whereabouts {
          Button(strings(S.map_my_location), systemImage: "location") { locate(whereabouts) }
            .labelStyle(.iconOnly).disabled(busy)
        }
      }
      .padding()
      Button { chosen(pin) } label: {
        Text(strings(S.map_location_picker_page_use_location))
      }
      .button(.main, wide: true).padding([.horizontal, .bottom])
    }
    .navigationTitle(strings(S.location))
    .inlineTitle()
  }

  /// Without asking anything first: the map page explains a refusal, here the button just does nothing more.
  private func locate(_ whereabouts: any Whereabouts) {
    busy = true
    Task {
      defer { busy = false }
      let step = locateStep(servicesOn: await whereabouts.servicesOn, access: whereabouts.access)
      if step == .ask, !(await whereabouts.ask()) { return }
      guard step == .ask || step == .locate, let here = await whereabouts.now() else {
        edits.services.toasts.say(strings(S.map_cannot_get_user_location))
        return
      }
      pin = here
      control.move(to: here, zoom: 12, animated: !motion.reduced)
    }
  }
}
#endif
