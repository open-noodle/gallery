import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Home-screen widgets: a random photo of all, favorites or an album, and today's memories. Everything they show is on the
// shelf the app writes in the app group; this extension holds no token and asks no server.

@main
struct Widgets: WidgetBundle {
  var body: some Widget {
    RandomWidget()
    MemoriesWidget()
    PulseWidget()
    MosaicWidget()
    PersonWidget()
    BirthdaysWidget()
    CleanupWidget()
    BackupWidget()
    BackupControl()
    QuickWidget()
    SearchControl()
    OnThisDayControl()
    SpaceControl()
  }
}

enum Shelves {
  static let folder = ShelfFolder.appGroup(Bundle.main.object(forInfoDictionaryKey: "AppGroup") as? String)

  /// The extension's own strings, in the language the app speaks where it chose one.
  static func text(_ key: String) -> String {
    if let tag = folder?.language(), let path = Bundle.main.path(forResource: tag, ofType: "lproj"), let bundle = Bundle(path: path) {
      return bundle.localizedString(forKey: key, value: nil, table: nil)
    }
    return Bundle.main.localizedString(forKey: key, value: nil, table: nil)
  }

  /// What the widget is drawn at. Its scale is not known here; 3 is the largest, and a picture is never decoded past its own size.
  static func pixels(_ size: CGSize) -> CGSize {
    CGSize(width: size.width * 3, height: size.height * 3)
  }

  static func millis(_ date: Date) -> Int64 { Int64(max(0, date.timeIntervalSince1970 * 1000)) }

  static func contents() -> ShelfContents { folder?.contents() ?? .signedOut }

  /// The photo frame's state for this kind, source and size: kept in the group's folder, made the first time. Without a folder
  /// (an unsigned build), one for now.
  static func state(kind: String, source: WidgetSource, family: WidgetFamily, now: Date) -> WidgetState {
    let key = WidgetStateKey(kind: kind, identity: source.identity, family: name(family))
    return folder?.widgetState(key, now: millis(now)) ?? WidgetState(seed: WidgetState.newSeed(), start: millis(now))
  }

  /// The size's name in a state key, the same on both apps.
  static func name(_ family: WidgetFamily) -> String {
    switch family {
    case .systemSmall: "systemSmall"
    case .systemMedium: "systemMedium"
    case .systemLarge: "systemLarge"
    case .systemExtraLarge: "systemExtraLarge"
    case .accessoryCircular: "accessoryCircular"
    case .accessoryRectangular: "accessoryRectangular"
    case .accessoryInline: "accessoryInline"
    @unknown default: "\(family)"
    }
  }

  static func policy(_ reload: WidgetTimelinePlan.Reload) -> TimelineReloadPolicy {
    switch reload {
    case .atEnd: .atEnd
    case let .after(date): .after(date)
    case .never: .never
    }
  }

  static func timeline(
    _ plan: WidgetTimelinePlan, fullColor: Bool, kind: PhotoEntry.Kind, identity: String = "", family: String = ""
  ) -> Timeline<PhotoEntry> {
    if let wish = plan.wish { try? folder?.wish(wish, now: millis(Date())) }
    let entries = plan.entries.map { PhotoEntry($0, fullColor: fullColor, kind: kind, identity: identity, family: family) }
    return Timeline(entries: entries, policy: policy(plan.reload))
  }

  /// The language the app speaks, for dates.
  static var locale: Locale { folder?.language().map(Locale.init(identifier:)) ?? .autoupdatingCurrent }

  /// `yyyy-MM-dd` as the widget says it: month and year, or with its day.
  static func date(_ text: String?, withDay: Bool = false) -> String? {
    guard let text else { return nil }
    let parts = text.split(separator: "-").compactMap { Int($0) }
    guard parts.count == 3 else { return nil }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    guard let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12)) else { return nil }
    let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: .gmt)
    return withDay ? date.formatted(style.day().month(.abbreviated).year()) : date.formatted(style.month(.abbreviated).year())
  }

  /// A key whose text has `{name}` in it.
  static func text(_ key: String, name: String) -> String { text(key).replacingOccurrences(of: "{name}", with: name) }
}


struct PhotoEntry: TimelineEntry {
  enum Kind { case random, memories }

  let date: Date
  let plan: WidgetEntryPlan?
  let fullColor: Bool
  let kind: Kind
  /// The source and size, for the state a large frame's buttons move.
  var identity = ""
  var family = ""
  /// The widget gallery's: drawn from what the extension bundles, never the shelf.
  var isSample = false

  init(_ plan: WidgetEntryPlan?, fullColor: Bool, kind: Kind, identity: String = "", family: String = "", date: Date = Date()) {
    self.date = plan?.date ?? date
    self.plan = plan
    self.fullColor = fullColor
    self.kind = kind
    self.identity = identity
    self.family = family
  }

  var relevance: TimelineEntryRelevance? { plan?.relevance.map { TimelineEntryRelevance(score: $0) } }

  static func sample(_ family: WidgetFamily, kind: Kind) -> PhotoEntry {
    var entry = PhotoEntry(nil, fullColor: false, kind: kind, family: Shelves.name(family))
    entry.isSample = true
    return entry
  }
}

// MARK: Photo frame (kind `random`)

/// All photos, favorites, an album, a Space, a person or somebody of a Space, as the app listed them. An album keeps its bare
/// id, as the first widgets stored it; the others are their identities. Nothing here asks the server.
struct WidgetAlbum: AppEntity {
  // One per line: the App Intents metadata reader cannot name two.
  static let all = "all"
  static let favorites = "favorites"

  let id: String
  let name: String
  var subtitle: String?

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "album") }
  static var defaultQuery: WidgetAlbumQuery { WidgetAlbumQuery() }
  var displayRepresentation: DisplayRepresentation {
    if let subtitle { return DisplayRepresentation(title: "\(name)", subtitle: "\(subtitle)") }
    return DisplayRepresentation(title: "\(name)")
  }

  /// `all`, `favorites`, an album's bare id or a source's identity. An id of a kind this build does not know is not found, never
  /// all photos.
  var source: WidgetSource { WidgetSource(entity: id) }
}

struct WidgetAlbumQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [WidgetAlbum] {
    let known = Self.sections().flatMap(\.choices)
    // One that is gone stays chosen; the widget says it is not found.
    return identifiers.map { id in
      known.first { $0.id == id }.map(Self.entity) ?? WidgetAlbum(id: id, name: Shelves.text("widget_album_missing"))
    }
  }

  /// All photos and favorites, then albums, Spaces and people, each a section.
  func suggestedEntities() async throws -> IntentItemCollection<WidgetAlbum> { Self.collection(Self.sections()) }

  func entities(matching string: String) async throws -> IntentItemCollection<WidgetAlbum> {
    Self.collection(WidgetChoices.matching(string, Self.sections(), said: Shelves.text))
  }

  static func sections() -> [WidgetChoiceSection] { WidgetChoices.sections(Shelves.folder?.shelf()) }

  static func entity(_ choice: WidgetChoice) -> WidgetAlbum {
    // All photos and favorites are named by a key.
    let name = choice.id == WidgetAlbum.all || choice.id == WidgetAlbum.favorites ? Shelves.text(choice.name) : choice.name
    return WidgetAlbum(id: choice.id, name: name, subtitle: choice.subtitle)
  }

  static func collection(_ sections: [WidgetChoiceSection]) -> IntentItemCollection<WidgetAlbum> {
    IntentItemCollection(sections: sections.map { section in
      IntentItemSection(LocalizedStringResource(stringLiteral: Shelves.text(section.title)), items: section.choices.map { IntentItem(entity($0)) })
    })
  }
}

/// What a photo frame says under its photo.
enum WidgetCaption: String, AppEnum {
  case off, placeAndDate, collectionName

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_caption") }
  static var caseDisplayRepresentations: [WidgetCaption: DisplayRepresentation] {
    [.off: "widget_caption_off", .placeAndDate: "widget_caption_place_date", .collectionName: "widget_caption_collection_name"]
  }

  var mode: WidgetCaptionMode { WidgetCaptionMode(rawValue: rawValue) ?? .off }
}

struct RandomIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "select_album" }
  static var description: IntentDescription { IntentDescription("widget_photo_frame_description_ios") }

  @Parameter(title: "album")
  var album: WidgetAlbum?

  /// Kept for widgets placed before captions: unset, the caption follows it. Not offered any more.
  @Parameter(title: "widget_show_album_name_ios", default: false)
  var showAlbumName: Bool

  @Parameter(title: "widget_caption")
  var caption: WidgetCaption?

  @Parameter(title: "widget_full_color", default: false)
  var fullColor: Bool

  static var parameterSummary: some ParameterSummary {
    Summary("\(\.$album)") {
      \.$caption
      \.$fullColor
    }
  }
}

/// A large frame's previous, shuffle or next. It runs in the extension: it moves the state in the group's folder, and the system
/// builds the timeline again (`specs/2026-12-15-native-widgets-design.md`, "1. Photo frame").
struct FrameStepIntent: AppIntent {
  static var title: LocalizedStringResource { "widget_next_photo" }
  static var isDiscoverable: Bool { false }

  @Parameter(title: "album")
  var identity: String
  @Parameter(title: "album")
  var family: String
  @Parameter(title: "album")
  var step: String

  init() {}

  init(identity: String, family: String, step: WidgetStep) {
    self.identity = identity
    self.family = family
    self.step = step.rawValue
  }

  func perform() async throws -> some IntentResult {
    if let step = WidgetStep(rawValue: step) {
      let key = WidgetStateKey(kind: WidgetKinds.random, identity: identity, family: family)
      try Shelves.folder?.step(key, step, now: Shelves.millis(Date()))
    }
    return .result()
  }
}

struct RandomProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> PhotoEntry { .sample(context.family, kind: .random) }

  func snapshot(for configuration: RandomIntent, in context: Context) async -> PhotoEntry {
    guard case .ready = Shelves.contents() else { return .sample(context.family, kind: .random) }
    return timeline(configuration, context).entries.first ?? placeholder(in: context)
  }

  func timeline(for configuration: RandomIntent, in context: Context) async -> Timeline<PhotoEntry> {
    timeline(configuration, context)
  }

  private func timeline(_ configuration: RandomIntent, _ context: Context) -> Timeline<PhotoEntry> {
    let now = Date(), source = configuration.album?.source ?? .all, family = Shelves.name(context.family)
    let caption = WidgetCaptionMode.resolve(configuration.caption?.mode, showAlbumName: configuration.showAlbumName)
    let plan = WidgetPlanner.frame(
      source, caption: caption, size: HomeWidgetSize(family: family), shelf: Shelves.contents(), pixels: Shelves.pixels(context.displaySize),
      now: now, state: Shelves.state(kind: WidgetKinds.random, source: source, family: context.family, now: now)
    )
    return Shelves.timeline(plan, fullColor: configuration.fullColor, kind: .random, identity: source.identity, family: family)
  }
}

struct RandomWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.random, intent: RandomIntent.self, provider: RandomProvider()) { entry in
      FrameView(entry: entry).containerBackground(.regularMaterial, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .systemExtraLarge])
    .configurationDisplayName("widget_photo_frame_title")
    .description("widget_photo_frame_description_ios")
  }
}

// MARK: Memories

struct MemoriesIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "memories" }
  static var description: IntentDescription { IntentDescription("widget_memories_description") }

  @Parameter(title: "widget_full_color", default: false)
  var fullColor: Bool
}

struct MemoriesProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> PhotoEntry { .sample(context.family, kind: .memories) }

  func snapshot(for configuration: MemoriesIntent, in context: Context) async -> PhotoEntry {
    guard case .ready = Shelves.contents() else { return .sample(context.family, kind: .memories) }
    return timeline(configuration, context).entries.first ?? placeholder(in: context)
  }

  func timeline(for configuration: MemoriesIntent, in context: Context) async -> Timeline<PhotoEntry> {
    timeline(configuration, context)
  }

  private func timeline(_ configuration: MemoriesIntent, _ context: Context) -> Timeline<PhotoEntry> {
    let now = Date()
    let plan = WidgetPlanner.onThisDay(
      shelf: Shelves.contents(), size: HomeWidgetSize(family: Shelves.name(context.family)), pixels: Shelves.pixels(context.displaySize),
      now: now,
      state: Shelves.state(kind: "memories", source: .memories, family: context.family, now: now)
    )
    return Shelves.timeline(
      plan, fullColor: configuration.fullColor, kind: .memories, identity: "memories", family: Shelves.name(context.family)
    )
  }
}

struct MemoriesWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.memories, intent: MemoriesIntent.self, provider: MemoriesProvider()) { entry in
      MemoriesView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .systemExtraLarge])
    .configurationDisplayName("widget_on_this_day")
    .description("widget_on_this_day_description_ios")
  }
}

// MARK: Drawing

/// The photo filling the widget, decoded while drawn, one entry at a time, so a timeline of twelve never holds twelve pictures
/// (30 MB). Marked privacy-sensitive: the system hides it where the phone's settings say so while it is locked.
struct PhotoFill: View {
  let photo: ShelfPhoto
  let pixels: CGSize
  let fullColor: Bool

  var body: some View {
    if let file = Shelves.folder?.picture(photo), let image = ShelfPictures.decode(file, target: pixels) {
      Color.clear.overlay {
        Image(decorative: image, scale: 1).resizable().widgetAccentedRenderingMode(fullColor ? .fullColor : .accentedDesaturated)
          .scaledToFill()
      }
      .clipped()
      .privacySensitive()
    } else {
      Color.gray.opacity(0.3)
    }
  }
}

/// The darkening under white text, as the mockup's `.shade`.
struct Shade: View {
  var body: some View {
    LinearGradient(stops: [.init(color: .clear, location: 0.45), .init(color: .black.opacity(0.6), location: 1)], startPoint: .top, endPoint: .bottom)
  }
}

/// A source's name top-left, with a Space's colour or what the source is.
struct BadgeView: View {
  let badge: WidgetBadge

  var body: some View {
    HStack(spacing: 6) {
      switch badge.kind {
      case .space: Circle().fill(Self.color(badge.color)).frame(width: 8, height: 8)
      case .favorites: Image(systemName: "heart").font(.system(size: 11, weight: .semibold))
      case .album: Image(systemName: "rectangle.stack").font(.system(size: 11, weight: .semibold))
      case .person: Image(systemName: "person.crop.circle").font(.system(size: 11, weight: .semibold))
      case .memories: Image(systemName: "sparkles").font(.system(size: 11, weight: .semibold))
      }
      Text(name).lineLimit(1)
    }
    .font(.system(size: 12, weight: .semibold))
    .foregroundStyle(.white)
    .padding(.horizontal, 9)
    .padding(.vertical, 4)
    .background(Capsule().fill(.black.opacity(0.35)))
    .privacySensitive()
  }

  private var name: String {
    switch badge.kind {
    case .favorites: Shelves.text("favorites")
    case .memories: Shelves.text("widget_on_this_day")
    default: badge.name ?? ""
    }
  }

  /// A Space's colour by the server's name (`spaceGradientColors`).
  static func color(_ name: String?) -> Color {
    let rgb: UInt32 = switch name {
    case "pink": 0xF9A8D4
    case "red": 0xF87171
    case "yellow": 0xFDE047
    case "blue": 0x60A5FA
    case "green": 0x4ADE80
    case "purple": 0xC084FC
    case "orange": 0xFB923C
    case "gray": 0x9CA3AF
    case "amber": 0xFBBF24
    default: 0x6366F1
    }
    return Color(red: Double(rgb >> 16 & 0xFF) / 255, green: Double(rgb >> 8 & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
  }
}

/// White text bottom-left over the shade: a first line, and a smaller one under it.
struct CaptionView: View {
  let title: String?
  let detail: String?

  var body: some View {
    VStack(alignment: .leading, spacing: 1) {
      if let title { Text(title).font(.system(size: 13, weight: .semibold)).lineLimit(2) }
      if let detail { Text(detail).font(.system(size: 12, weight: .medium)).opacity(0.85).lineLimit(1) }
    }
    .foregroundStyle(.white)
    .shadow(color: .black.opacity(0.5), radius: 1.5, y: 1)
    .privacySensitive()
  }
}

/// The photo frame: the photo with its caption, a badge from medium up, and previous / shuffle / next at large.
struct FrameView: View {
  let entry: PhotoEntry

  var body: some View {
    if entry.isSample {
      FrameSample(family: entry.family)
    } else if let plan = entry.plan, let photo = plan.photo {
      let detail = [Shelves.date(plan.captionDate), plan.from.map { Shelves.text("widget_from_owner", name: $0) }].compactMap(\.self)
      ZStack {
        PhotoFill(photo: photo, pixels: plan.pixels, fullColor: entry.fullColor)
        if plan.caption != nil || !detail.isEmpty || plan.controls { Shade() }
        VStack(alignment: .leading) {
          if let badge = plan.badge { BadgeView(badge: badge) }
          Spacer(minLength: 0)
          HStack(alignment: .bottom, spacing: 8) {
            CaptionView(title: plan.caption, detail: detail.isEmpty ? nil : detail.joined(separator: " · "))
            Spacer(minLength: 0)
            if plan.controls { FrameControls(identity: entry.identity, family: entry.family) }
          }
        }
        .padding(plan.controls ? 12 : 12)
      }
      .widgetURL(plan.link)
      .accessibilityElement(children: .contain)
      .accessibilityLabel(plan.caption ?? "")
    } else {
      MessageView(message: entry.plan?.message)
    }
  }
}

/// Previous, shuffle and next: each runs `FrameStepIntent` in the extension.
struct FrameControls: View {
  let identity: String
  let family: String

  var body: some View {
    HStack(spacing: 8) {
      button(.previous, "chevron.left", "widget_previous_photo")
      button(.shuffle, "shuffle", "widget_shuffle_photos")
      button(.next, "chevron.right", "widget_next_photo")
    }
  }

  private func button(_ step: WidgetStep, _ symbol: String, _ label: String) -> some View {
    Button(intent: FrameStepIntent(identity: identity, family: family, step: step)) {
      Image(systemName: symbol)
        .font(.system(size: 15, weight: .semibold))
        .foregroundStyle(.white)
        .frame(width: 36, height: 36)
        .background(Circle().fill(.black.opacity(0.35)))
    }
    .buttonStyle(.plain)
    .accessibilityLabel(Shelves.text(label))
  }
}

/// What is the matter, instead of a photo.
struct MessageView: View {
  let message: WidgetMessage?

  var body: some View {
    VStack(spacing: 8) {
      Image(systemName: "photo.on.rectangle")
        .font(.title)
        .widgetAccentable()
      if let message {
        Text(Shelves.text(message.rawValue))
          .font(.footnote)
          .multilineTextAlignment(.center)
          .minimumScaleFactor(0.5)
          .foregroundStyle(.secondary)
      }
    }
    .padding()
  }
}

// MARK: Samples

/// A drawn photo for the widget gallery, which the system keeps: never one of the shelf's (`specs/2026-12-15-native-widgets-design.md`,
/// "Previews").
struct SampleArt: View {
  enum Scene { case sunset, snow }
  let scene: Scene

  var body: some View {
    GeometryReader { box in
      let w = box.size.width, h = box.size.height
      switch scene {
      case .sunset:
        ZStack(alignment: .top) {
          LinearGradient(colors: [Color(red: 1, green: 0.48, blue: 0.36), Color(red: 1, green: 0.66, blue: 0.48)], startPoint: .top, endPoint: .bottom)
          Circle().fill(Color(red: 0.96, green: 0.82, blue: 0.5)).frame(width: w * 0.3).offset(y: h * 0.62 - w * 0.15)
          Rectangle().fill(Color(red: 0.18, green: 0.24, blue: 0.42)).frame(height: h * 0.38).offset(y: h * 0.62)
        }
      case .snow:
        ZStack(alignment: .bottom) {
          LinearGradient(colors: [Color(red: 0.75, green: 0.85, blue: 0.94), .white], startPoint: .top, endPoint: .bottom)
          Path { path in
            path.move(to: CGPoint(x: 0, y: h * 0.75))
            path.addLine(to: CGPoint(x: w * 0.3, y: h * 0.2))
            path.addLine(to: CGPoint(x: w * 0.5, y: h * 0.5))
            path.addLine(to: CGPoint(x: w * 0.7, y: h * 0.1))
            path.addLine(to: CGPoint(x: w, y: h * 0.7))
            path.addLine(to: CGPoint(x: w, y: h))
            path.addLine(to: CGPoint(x: 0, y: h))
          }
          .fill(.white)
          HStack(spacing: 0) {
            ForEach(0..<8, id: \.self) { _ in
              Triangle().fill(Color(red: 0.17, green: 0.29, blue: 0.24)).frame(height: h * 0.3)
            }
          }
          .padding(.bottom, h * 0.05)
        }
      }
    }
  }
}

struct Triangle: Shape {
  func path(in rect: CGRect) -> Path {
    Path { path in
      path.move(to: CGPoint(x: rect.midX, y: rect.minY))
      path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
      path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
      path.closeSubpath()
    }
  }
}

/// The frame as the gallery shows it: a sample photo with a place and a date, the badge and buttons where the size has them.
struct FrameSample: View {
  let family: String

  var body: some View {
    let size = HomeWidgetSize(family: family)
    ZStack {
      SampleArt(scene: .sunset)
      Shade()
      VStack(alignment: .leading) {
        if size.isWide { BadgeView(badge: WidgetBadge(kind: .favorites)) }
        Spacer(minLength: 0)
        HStack(alignment: .bottom) {
          CaptionView(title: "Lisbon", detail: Shelves.date("2024-05-02"))
          Spacer(minLength: 0)
          if size.hasControls {
            HStack(spacing: 8) {
              ForEach(["chevron.left", "shuffle", "chevron.right"], id: \.self) { symbol in
                Image(systemName: symbol).font(.system(size: 15, weight: .semibold)).foregroundStyle(.white)
                  .frame(width: 36, height: 36).background(Circle().fill(.black.opacity(0.35)))
              }
            }
          }
        }
      }
      .padding(12)
    }
  }
}

// MARK: On this day

/// Today's memories: led by how long ago the first was; from medium up each memory has its row, which opens it.
struct MemoriesView: View {
  let entry: PhotoEntry

  var body: some View {
    if entry.isSample {
      MemoriesSample(family: entry.family)
    } else if let plan = entry.plan, let photo = plan.photo {
      if photo.memory == nil {
        // No memories today: a photo of all, without years.
        FrameView(entry: entry)
      } else {
        switch HomeWidgetSize(family: entry.family) {
        case .small: hero(plan, photo, big: 20, detail: [title(photo), Shelves.date(photo.takenAt, withDay: true)])
        case .medium: medium(plan, photo)
        case .large, .extraLarge: large(plan, photo)
        }
      }
    } else {
      MessageView(message: entry.plan?.message)
    }
  }

  /// The memory's title, where it says more than how long ago it was.
  private func title(_ photo: ShelfPhoto) -> String? {
    guard let memory = photo.memory else { return photo.caption }
    return memory.title == memory.yearsAgoText ? nil : memory.title
  }

  private func hero(_ plan: WidgetEntryPlan, _ photo: ShelfPhoto, big: CGFloat, detail: [String?]) -> some View {
    let lead = photo.memory?.yearsAgoText ?? title(photo) ?? ""
    let rest = (photo.memory?.yearsAgoText == nil ? Array(detail.dropFirst()) : detail).compactMap(\.self)
    return ZStack(alignment: .bottomLeading) {
      PhotoFill(photo: photo, pixels: plan.pixels, fullColor: entry.fullColor)
      Shade()
      VStack(alignment: .leading, spacing: 2) {
        Text(lead).font(.system(size: big, weight: .bold)).lineLimit(2).minimumScaleFactor(0.7)
        if !rest.isEmpty { Text(rest.joined(separator: " · ")).font(.system(size: 12, weight: .medium)).opacity(0.85).lineLimit(2) }
      }
      .foregroundStyle(.white)
      .shadow(color: .black.opacity(0.5), radius: 1.5, y: 1)
      .privacySensitive()
      .padding(12)
    }
    .widgetURL(plan.link)
  }

  private func medium(_ plan: WidgetEntryPlan, _ photo: ShelfPhoto) -> some View {
    HStack(spacing: 0) {
      ZStack(alignment: .topLeading) {
        PhotoFill(photo: photo, pixels: CGSize(width: plan.pixels.width / 2, height: plan.pixels.height), fullColor: entry.fullColor)
        if let badge = plan.badge { BadgeView(badge: badge).padding(10) }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .widgetURL(plan.link)
      VStack(alignment: .leading, spacing: 9) {
        ForEach(plan.rows, id: \.id) { row in
          Link(destination: row.link.url ?? URL(string: "about:blank")!) {
            HStack(spacing: 10) {
              Thumb(photo: row, side: 34, fullColor: entry.fullColor)
              VStack(alignment: .leading, spacing: 1) {
                Text(row.memory?.title ?? row.caption ?? "").font(.system(size: 13, weight: .semibold)).lineLimit(1)
                Text([String(row.takenAt?.prefix(4) ?? ""), row.memory?.countText].compactMap { $0?.isEmpty == false ? $0 : nil }
                  .joined(separator: " · "))
                  .font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
              }
              .privacySensitive()
            }
          }
        }
      }
      .padding(14)
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }
  }

  private func large(_ plan: WidgetEntryPlan, _ photo: ShelfPhoto) -> some View {
    GeometryReader { box in
      VStack(spacing: 0) {
        hero(plan, photo, big: 22, detail: [title(photo), photo.memory?.countText])
          .frame(height: box.size.height * 0.62)
        HStack(alignment: .top) {
          ForEach(Array(plan.rows.enumerated()), id: \.offset) { at, row in
            if at > 0 { Spacer(minLength: 0) }
            Link(destination: row.link.url ?? URL(string: "about:blank")!) {
              VStack(spacing: 5) {
                Thumb(photo: row, side: 66, height: 72, fullColor: entry.fullColor)
                Text(String(row.takenAt?.prefix(4) ?? "")).font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
              }
            }
          }
        }
        .padding(.horizontal, 14)
        .frame(maxHeight: .infinity)
      }
    }
  }
}

/// A memory's photo as a rounded thumbnail, decoded at its own size.
struct Thumb: View {
  let photo: ShelfPhoto
  let side: CGFloat
  var height: CGFloat?
  let fullColor: Bool

  var body: some View {
    PhotoFill(photo: photo, pixels: CGSize(width: side * 3, height: (height ?? side) * 3), fullColor: fullColor)
      .frame(width: side, height: height ?? side)
      .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
  }
}

/// On this day as the gallery shows it: drawn sample photos, never the shelf's.
struct MemoriesSample: View {
  let family: String

  var body: some View {
    let size = HomeWidgetSize(family: family), date = Shelves.date("2023-12-15", withDay: true) ?? ""
    switch size {
    case .small:
      ZStack(alignment: .bottomLeading) {
        SampleArt(scene: .snow)
        Shade()
        sampleCaption(Shelves.text("widget_on_this_day"), "Snow day · \(date)", big: 20)
      }
    case .medium:
      HStack(spacing: 0) {
        ZStack(alignment: .topLeading) {
          SampleArt(scene: .snow)
          BadgeView(badge: WidgetBadge(kind: .memories)).padding(10)
        }
        VStack(alignment: .leading, spacing: 9) {
          ForEach(Array([("Snow day", SampleArt.Scene.snow, "2023"), ("Vienna markets", .sunset, "2021"), ("Lake", .snow, "2016")].enumerated()),
                  id: \.offset) { _, row in
            HStack(spacing: 10) {
              SampleArt(scene: row.1).frame(width: 34, height: 34).clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
              VStack(alignment: .leading, spacing: 1) {
                Text(row.0).font(.system(size: 13, weight: .semibold)).lineLimit(1)
                Text(row.2).font(.system(size: 12)).foregroundStyle(.secondary)
              }
            }
          }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
      }
    case .large, .extraLarge:
      GeometryReader { box in
        VStack(spacing: 0) {
          ZStack(alignment: .bottomLeading) {
            SampleArt(scene: .snow)
            Shade()
            sampleCaption(Shelves.text("widget_on_this_day"), "Snow day · \(date)", big: 22)
          }
          .frame(height: box.size.height * 0.62)
          HStack {
            ForEach(Array([("2023", SampleArt.Scene.snow), ("2021", .sunset), ("2019", .snow), ("2016", .sunset)].enumerated()), id: \.offset) { at, row in
              if at > 0 { Spacer(minLength: 0) }
              VStack(spacing: 5) {
                SampleArt(scene: row.1).frame(width: 66, height: 72).clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                Text(row.0).font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
              }
            }
          }
          .padding(.horizontal, 14)
          .frame(maxHeight: .infinity)
        }
      }
    }
  }

  private func sampleCaption(_ lead: String, _ detail: String, big: CGFloat) -> some View {
    VStack(alignment: .leading, spacing: 2) {
      Text(lead).font(.system(size: big, weight: .bold))
      Text(detail).font(.system(size: 12, weight: .medium)).opacity(0.85)
    }
    .foregroundStyle(.white)
    .padding(12)
  }
}
