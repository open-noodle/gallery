import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Quick actions (`specs/2026-12-15-native-widgets-design.md`, "8. Quick actions"): four doors into the app, and medium's search
// field above them. It reads no shelf; each tile is a link, which opens sign-in first where nobody is signed in. With it, the
// Control Center controls that remain ("System surfaces"): Search photos, On this day and Open a Space.

struct QuickEntry: TimelineEntry {
  let date: Date
}

struct QuickProvider: TimelineProvider {
  func placeholder(in context: Context) -> QuickEntry { QuickEntry(date: Date()) }

  func getSnapshot(in context: Context, completion: @escaping (QuickEntry) -> Void) { completion(QuickEntry(date: Date())) }

  /// Nothing changes but the language, which reloads every kind.
  func getTimeline(in context: Context, completion: @escaping (Timeline<QuickEntry>) -> Void) {
    completion(Timeline(entries: [QuickEntry(date: Date())], policy: .never))
  }
}

struct QuickWidget: Widget {
  var body: some WidgetConfiguration {
    StaticConfiguration(kind: WidgetKinds.quick, provider: QuickProvider()) { _ in
      QuickView().containerBackground(.background, for: .widget)
    }
    .supportedFamilies([.systemSmall, .systemMedium])
    // Doors into the app make no sense on a nightstand.
    .disfavoredLocations([.standBy], for: [.systemSmall])
    .configurationDisplayName("widget_quick_title")
    .description("widget_quick_description")
  }
}

struct QuickView: View {
  @Environment(\.widgetFamily) private var family

  private var plan: QuickPlan { WidgetPlanner.quick(family: Shelves.name(family)) }

  var body: some View {
    Group {
      if family == .systemMedium { medium } else { small }
    }
    .environment(\.locale, Shelves.locale)
  }

  private var small: some View {
    let tiles = plan.tiles
    return Grid(horizontalSpacing: 8, verticalSpacing: 8) {
      GridRow { tile(tiles[0]); tile(tiles[1]) }
      GridRow { tile(tiles[2]); tile(tiles[3]) }
    }
  }

  private var medium: some View {
    VStack(spacing: 10) {
      if let field = plan.field, let url = field.link.url {
        Link(destination: url) {
          HStack(spacing: 8) {
            Image(systemName: field.symbol).font(.system(size: 15, weight: .semibold)).widgetAccentable()
            SaidText(field.title).font(.system(size: 15)).lineLimit(1).minimumScaleFactor(0.7)
            Spacer(minLength: 0)
          }
          .foregroundStyle(.secondary)
          .padding(.horizontal, 14).padding(.vertical, 10)
          .background(Capsule().fill(.fill.tertiary))
        }
      }
      HStack(spacing: 8) { ForEach(plan.tiles, id: \.id) { tile($0) } }
    }
  }

  @ViewBuilder
  private func tile(_ tile: QuickTile) -> some View {
    if let url = tile.link.url {
      Link(destination: url) {
        VStack(alignment: .leading, spacing: 0) {
          Image(systemName: tile.symbol).font(.system(size: 17, weight: .semibold)).foregroundStyle(Color.accentColor).widgetAccentable()
          Spacer(minLength: 4)
          SaidText(tile.title).font(.system(size: 12, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.6)
        }
        .padding(9)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.fill.tertiary))
      }
    }
  }
}

// MARK: Controls

/// Search with the keyboard up.
struct SearchControl: ControlWidget {
  static let kind = "search-photos"

  var body: some ControlWidgetConfiguration {
    StaticControlConfiguration(kind: Self.kind) {
      ControlWidgetButton(action: OpenGalleryIntent(.search)) {
        Label(Shelves.text("widget_control_search_ios"), systemImage: "magnifyingglass")
      }
    }
    .displayName("widget_control_search_ios")
    .description("widget_control_search_description_ios")
  }
}

/// Today's memories.
struct OnThisDayControl: ControlWidget {
  static let kind = "on-this-day"

  var body: some ControlWidgetConfiguration {
    StaticControlConfiguration(kind: Self.kind) {
      ControlWidgetButton(action: OpenGalleryIntent(.memories)) {
        Label(Shelves.text("widget_on_this_day"), systemImage: "sparkles")
      }
    }
    .displayName("widget_on_this_day")
    .description("widget_control_memories_description_ios")
  }
}

struct SpaceControlIntent: ControlConfigurationIntent {
  static var title: LocalizedStringResource { "widget_control_space_ios" }
  static var description: IntentDescription { IntentDescription("widget_control_space_description_ios") }

  /// Unset: the Spaces tab.
  @Parameter(title: "widget_space")
  var space: SpaceTarget?
}

/// One Space the viewer chose, or the Spaces tab.
struct SpaceControl: ControlWidget {
  static let kind = "open-space"

  var body: some ControlWidgetConfiguration {
    AppIntentControlConfiguration(kind: Self.kind, intent: SpaceControlIntent.self) { configuration in
      let space = configuration.space ?? SpaceTarget(id: SpaceTarget.all, name: Shelves.text("widget_control_space_ios"))
      ControlWidgetButton(action: OpenSpaceIntent(space)) {
        Label(space.name, systemImage: "person.2")
      }
    }
    .displayName("widget_control_space_ios")
    .description("widget_control_space_description_ios")
    .promptsForUserConfiguration()
  }
}
