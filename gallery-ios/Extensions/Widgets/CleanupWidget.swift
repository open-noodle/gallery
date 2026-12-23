import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Cleanup (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"): the room the Cleanup overview says could be freed, and at
// medium its three largest queues. The figures are the overview's when the app last fetched them; more than a day old, they say
// so. A queue's row opens Cleanup on that queue; the rest of the widget opens Cleanup.

struct CleanupEntry: TimelineEntry {
  let date: Date
  let plan: CleanupPlan?
  /// The widget gallery's: drawn, never the shelf.
  var isSample = false
}

struct CleanupProvider: TimelineProvider {
  func placeholder(in context: Context) -> CleanupEntry { CleanupEntry(date: Date(), plan: nil, isSample: true) }

  func getSnapshot(in context: Context, completion: @escaping (CleanupEntry) -> Void) {
    // The gallery shows the sample until the app has written figures (it does once the widget is placed).
    let entry = entries(context).first
    completion(entry.flatMap { context.isPreview && $0.plan?.message != nil ? nil : $0 } ?? placeholder(in: context))
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<CleanupEntry>) -> Void) {
    let now = Date(), family = Shelves.name(context.family), contents = Shelves.contents()
    let plan = WidgetPlanner.cleanup(family: family, shelf: contents, now: now)
    if let wish = plan.wish { try? Shelves.folder?.wish(wish, now: Shelves.millis(now)) }
    var entries = [CleanupEntry(date: now, plan: plan)]
    // Fresh figures turn stale on their own: that moment is an entry, and the timeline is asked for again after it.
    if plan.stale == nil, plan.message == nil, case let .after(at) = plan.reload {
      entries.append(CleanupEntry(date: at, plan: WidgetPlanner.cleanup(family: family, shelf: contents, now: at)))
    }
    completion(Timeline(entries: entries, policy: Shelves.policy(entries.last?.plan?.reload ?? plan.reload)))
  }

  private func entries(_ context: Context) -> [CleanupEntry] {
    let now = Date()
    return [CleanupEntry(date: now, plan: WidgetPlanner.cleanup(family: Shelves.name(context.family), shelf: Shelves.contents(), now: now))]
  }
}

struct CleanupWidget: Widget {
  var body: some WidgetConfiguration {
    StaticConfiguration(kind: WidgetKinds.cleanup, provider: CleanupProvider()) { entry in
      CleanupView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium])
    // Not for a nightstand.
    .disfavoredLocations([.standBy], for: [.systemSmall])
    .configurationDisplayName("cleanup")
    .description("widget_cleanup_description")
  }
}

// MARK: Drawing

struct CleanupView: View {
  let entry: CleanupEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let plan = entry.isSample ? CleanupSample.plan(Shelves.name(family)) : entry.plan {
        if let message = plan.message {
          CleanupMessage(message: message)
        } else if family == .systemMedium {
          medium(plan).widgetURL(entry.isSample ? nil : plan.link?.url)
        } else {
          small(plan).widgetURL(entry.isSample ? nil : plan.link?.url)
        }
      } else {
        CleanupMessage(message: nil)
      }
    }
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
  }

  private var icon: some View {
    Image(systemName: "sparkles")
      .font(.system(size: 15, weight: .semibold))
      .foregroundStyle(.tint)
      .frame(width: 30, height: 30)
      .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(.tint.opacity(0.15)))
      .widgetAccentable()
  }

  /// "1.8 GiB", "you could free", and Review; with nothing to free, says so.
  private func small(_ plan: CleanupPlan) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack(alignment: .top, spacing: 6) {
        icon
        Spacer(minLength: 0)
        if let stale = plan.stale {
          SaidText(stale).font(.system(size: 11)).foregroundStyle(.secondary).lineLimit(2).multilineTextAlignment(.trailing)
        }
      }
      Spacer(minLength: 0)
      if plan.isEmpty {
        if let title = plan.title { SaidText(title).font(.system(size: 15, weight: .semibold)).lineLimit(3).minimumScaleFactor(0.8) }
      } else {
        Text(verbatim: formatBytes(plan.bytes))
          .font(.system(size: 28, weight: .bold).monospacedDigit()).lineLimit(1).minimumScaleFactor(0.6)
          .privacySensitive()
        if let title = plan.title {
          SaidText(title).font(.system(size: 13)).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8).padding(.top, 1)
        }
        if let action = plan.action {
          SaidText(action)
            .font(.system(size: 13, weight: .semibold))
            .lineLimit(1)
            .padding(.horizontal, 12).padding(.vertical, 5)
            .foregroundStyle(.white)
            .background(Capsule().fill(.tint))
            .widgetAccentable()
            .padding(.top, 8)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    .padding(14)
  }

  /// "Cleanup", "1.8 GiB to free", and up to three queues side by side; each opens its queue.
  private func medium(_ plan: CleanupPlan) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack(alignment: .firstTextBaseline, spacing: 6) {
        Label {
          Text(verbatim: Shelves.text("cleanup")).font(.system(size: 14, weight: .semibold)).lineLimit(1)
        } icon: {
          Image(systemName: "sparkles").font(.system(size: 13, weight: .semibold))
        }
        .foregroundStyle(.tint)
        .widgetAccentable()
        Spacer(minLength: 8)
        VStack(alignment: .trailing, spacing: 1) {
          if !plan.isEmpty, let title = plan.title {
            SaidText(title).font(.system(size: 14, weight: .bold).monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7).privacySensitive()
          }
          if let stale = plan.stale { SaidText(stale).font(.system(size: 11)).foregroundStyle(.secondary).lineLimit(1) }
        }
      }
      .padding(.bottom, 10)
      if plan.isEmpty {
        Spacer(minLength: 0)
        HStack(spacing: 8) {
          Image(systemName: "checkmark.circle").font(.system(size: 20)).foregroundStyle(.tint).widgetAccentable()
          if let title = plan.title { SaidText(title).font(.system(size: 15, weight: .semibold)).lineLimit(2) }
        }
        .frame(maxWidth: .infinity)
        Spacer(minLength: 0)
      } else {
        HStack(alignment: .top, spacing: 8) {
          ForEach(0..<WidgetPlanner.cleanupRows, id: \.self) { at in
            if at < plan.rows.count {
              CleanupQueueView(row: plan.rows[at], isSample: entry.isSample)
            } else {
              Color.clear.frame(maxWidth: .infinity, maxHeight: 1)
            }
          }
        }
        Spacer(minLength: 0)
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .padding(14)
  }
}

/// A queue: its first photo or its symbol, its name, and its count with its size. A tap opens Cleanup on it.
struct CleanupQueueView: View {
  let row: CleanupRow
  var isSample = false
  @Environment(\.widgetNow) private var now

  var body: some View {
    let content = VStack(alignment: .leading, spacing: 4) {
      picture.frame(maxWidth: .infinity).frame(height: 58).clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
      SaidText(row.name).font(.system(size: 12, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.8)
      Text(verbatim: detail).font(.system(size: 12).monospacedDigit()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
        .privacySensitive()
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .accessibilityElement(children: .combine)
    // On the whole column: a link on the picture alone did not fire in the simulator.
    if !isSample, let url = row.link.url { Link(destination: url) { content } } else { content }
  }

  @ViewBuilder
  private var picture: some View {
    if isSample, row.picture != nil {
      SampleArt(scene: row.queue == "blurry" ? .snow : .sunset)
    } else if let url = row.picture.flatMap({ Shelves.folder?.picture($0) }),
              let image = ShelfPictures.decode(url, target: CGSize(width: 110 * 3, height: 58 * 3)) {
      Color.clear.overlay {
        Image(decorative: image, scale: 1).resizable().widgetAccentedRenderingMode(.accentedDesaturated).scaledToFill()
      }
      .privacySensitive()
    } else {
      Rectangle().fill(.tint.opacity(0.15))
        .overlay { Image(systemName: Self.symbol(row.queue)).font(.system(size: 20)).foregroundStyle(.tint) }
        .widgetAccentable()
    }
  }

  /// "6 files · 1.2 GiB", "52 · 80.0 MiB"; without bytes, the count alone.
  private var detail: String {
    let count = row.countText.map { Said.text($0, now: now) } ?? row.count.formatted(.number.locale(Shelves.locale))
    return row.bytes > 0 ? "\(count) · \(formatBytes(row.bytes))" : count
  }

  /// As the overview's cards draw a queue without a cover.
  static func symbol(_ queue: String) -> String {
    switch CleanupQueue(rawValue: queue) {
    case .bursts?: "square.stack.3d.down.right"
    case .duplicates?: "plus.square.on.square"
    case .screenshots?: "camera.viewfinder"
    case .blurry?: "aqi.medium"
    case .spaceHogs?: "externaldrive"
    default: "sparkles"
    }
  }
}

/// What is the matter: not written yet, not on this server, signed out.
struct CleanupMessage: View {
  let message: WidgetMessage?

  var body: some View {
    VStack(spacing: 8) {
      Image(systemName: "sparkles").font(.title2).foregroundStyle(.tint).widgetAccentable()
      if let message {
        Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
      }
    }
    .padding()
  }
}

// MARK: Sample

/// What the widget gallery shows: 1.8 GiB to free, from blurry shots, duplicates and large videos, as the mockup draws it.
enum CleanupSample {
  static func plan(_ family: String) -> CleanupPlan {
    var shelf = Shelf(writtenAt: 0, account: "sample")
    shelf.cleanup = ShelfCleanup(fetchedAt: Shelves.millis(Date()), bytes: 1_932_735_283, queues: [
      ShelfCleanupQueue(id: "space_hogs", count: 6, bytes: 1_288_490_189, picture: "sample"),
      ShelfCleanupQueue(id: "blurry", count: 38, bytes: 429_496_730, picture: "sample"),
      ShelfCleanupQueue(id: "duplicates", count: 12, bytes: 214_748_364),
    ])
    return WidgetPlanner.cleanup(family: family, shelf: .ready(shelf), now: Date())
  }
}
