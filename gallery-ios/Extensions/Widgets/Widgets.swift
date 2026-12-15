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

  static func timeline(_ plan: WidgetTimelinePlan, fullColor: Bool) -> Timeline<PhotoEntry> {
    if let wish = plan.wish { try? folder?.wish(wish, now: millis(Date())) }
    return Timeline(entries: plan.entries.map { PhotoEntry($0, fullColor: fullColor) }, policy: policy(plan.reload))
  }
}


struct PhotoEntry: TimelineEntry {
  let date: Date
  let plan: WidgetEntryPlan?
  let fullColor: Bool

  init(_ plan: WidgetEntryPlan?, fullColor: Bool, date: Date = Date()) {
    self.date = plan?.date ?? date
    self.plan = plan
    self.fullColor = fullColor
  }
}

// MARK: Random

/// All photos, favorites, or an album the app listed. Nothing here asks the server: what is listed is what the app wrote.
struct WidgetAlbum: AppEntity {
  // One per line: the App Intents metadata reader cannot name two.
  static let all = "all"
  static let favorites = "favorites"

  let id: String
  let name: String

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "album") }
  static var defaultQuery: WidgetAlbumQuery { WidgetAlbumQuery() }
  var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

  /// `all`, `favorites`, an album's bare id or a source's identity. An id of a kind this build does not know is not found, never
  /// all photos.
  var source: WidgetSource { WidgetSource(entity: id) }
}

struct WidgetAlbumQuery: EntityQuery {
  func entities(for identifiers: [String]) async throws -> [WidgetAlbum] {
    let known = try await suggestedEntities()
    // One that is gone stays chosen; the widget says it is not found.
    return identifiers.map { id in known.first { $0.id == id } ?? WidgetAlbum(id: id, name: Shelves.text("widget_album_missing")) }
  }

  func suggestedEntities() async throws -> [WidgetAlbum] {
    let albums = Shelves.folder?.shelf()?.albums ?? []
    // Albums only, by their bare id as the first widgets stored them; the other families join the picker in Batch 1.
    return [
      WidgetAlbum(id: WidgetAlbum.all, name: Shelves.text("all_photos")),
      WidgetAlbum(id: WidgetAlbum.favorites, name: Shelves.text("favorites")),
    ] + albums.map { WidgetAlbum(id: $0.id.description, name: $0.name) }
  }
}

struct RandomIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "select_album" }
  static var description: IntentDescription { IntentDescription("widget_random_description_ios") }

  @Parameter(title: "album")
  var album: WidgetAlbum?

  @Parameter(title: "widget_show_album_name_ios", default: false)
  var showAlbumName: Bool

  @Parameter(title: "widget_full_color", default: false)
  var fullColor: Bool
}

struct RandomProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> PhotoEntry { PhotoEntry(nil, fullColor: false) }

  func snapshot(for configuration: RandomIntent, in context: Context) async -> PhotoEntry {
    timeline(configuration, context).entries.first ?? placeholder(in: context)
  }

  func timeline(for configuration: RandomIntent, in context: Context) async -> Timeline<PhotoEntry> {
    timeline(configuration, context)
  }

  private func timeline(_ configuration: RandomIntent, _ context: Context) -> Timeline<PhotoEntry> {
    let now = Date(), source = configuration.album?.source
    let plan = WidgetPlanner.random(
      source, showAlbumName: configuration.showAlbumName, shelf: Shelves.contents(), pixels: Shelves.pixels(context.displaySize), now: now,
      state: Shelves.state(kind: "random", source: source ?? .all, family: context.family, now: now)
    )
    return Shelves.timeline(plan, fullColor: configuration.fullColor)
  }
}

struct RandomWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: "random", intent: RandomIntent.self, provider: RandomProvider()) { entry in
      PhotoView(entry: entry).containerBackground(.regularMaterial, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .systemExtraLarge])
    .configurationDisplayName("widget_random_title_ios")
    .description("widget_random_description_ios")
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
  func placeholder(in context: Context) -> PhotoEntry { PhotoEntry(nil, fullColor: false) }

  func snapshot(for configuration: MemoriesIntent, in context: Context) async -> PhotoEntry {
    timeline(configuration, context).entries.first ?? placeholder(in: context)
  }

  func timeline(for configuration: MemoriesIntent, in context: Context) async -> Timeline<PhotoEntry> {
    timeline(configuration, context)
  }

  private func timeline(_ configuration: MemoriesIntent, _ context: Context) -> Timeline<PhotoEntry> {
    let now = Date()
    let plan = WidgetPlanner.memories(
      shelf: Shelves.contents(), pixels: Shelves.pixels(context.displaySize), now: now,
      state: Shelves.state(kind: "memories", source: .memories, family: context.family, now: now)
    )
    return Shelves.timeline(plan, fullColor: configuration.fullColor)
  }
}

struct MemoriesWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: "memories", intent: MemoriesIntent.self, provider: MemoriesProvider()) { entry in
      PhotoView(entry: entry).containerBackground(.regularMaterial, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .systemExtraLarge])
    .configurationDisplayName("memories")
    .description("widget_memories_description")
  }
}

// MARK: Drawing

/// The photo filling the widget, with its caption; or what is the matter. Decoded while drawn, one entry at a time, so a
/// timeline of twelve never holds twelve pictures (30 MB).
struct PhotoView: View {
  let entry: PhotoEntry

  var body: some View {
    if let plan = entry.plan, let photo = plan.photo, let file = Shelves.folder?.picture(photo),
       let image = ShelfPictures.decode(file, target: plan.pixels) {
      ZStack(alignment: .bottomLeading) {
        Color.clear.overlay {
          Image(decorative: image, scale: 1).resizable().widgetAccentedRenderingMode(entry.fullColor ? .fullColor : .accentedDesaturated)
            .scaledToFill()
        }
        if let caption = plan.caption {
          Text(caption)
            .font(.callout)
            .lineLimit(2)
            .foregroundStyle(.white)
            .padding(6)
            .background(ContainerRelativeShape().fill(.black.opacity(0.6)))
            .padding(16)
        }
      }
      .widgetURL(plan.link)
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(plan.caption ?? "")
      .accessibilityAddTraits(.isImage)
    } else {
      VStack(spacing: 8) {
        Image(systemName: "photo.on.rectangle")
          .font(.title)
          .widgetAccentable()
        if let message = entry.plan?.message {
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
}
