import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Backup (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"): whether everything on this phone is backed up. Its counts
// are the shelf's and the upload extension's own file's; the app and that extension reload it when the state changes.

struct BackupEntry: TimelineEntry {
  let date: Date
  let plan: BackupPlan
  var isSample = false
}

struct BackupProvider: TimelineProvider {
  func placeholder(in context: Context) -> BackupEntry { BackupEntry(date: Date(), plan: Self.sample(context.family), isSample: true) }

  func getSnapshot(in context: Context, completion: @escaping (BackupEntry) -> Void) {
    guard case .ready = Shelves.contents() else { return completion(placeholder(in: context)) }
    completion(BackupEntry(date: Date(), plan: plan(context.family, now: Date())))
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<BackupEntry>) -> Void) {
    let now = Date(), plan = plan(context.family, now: now)
    // "Backed up 4 min ago" said again as time goes: every quarter hour for two hours, then every hour for a day.
    let offsets = (0..<8).map { Double($0) * 900 } + (2...24).map { Double($0) * 3600 }
    let entries = (plan.time == nil ? [0] : offsets).map { BackupEntry(date: now.addingTimeInterval($0), plan: plan) }
    completion(Timeline(entries: entries, policy: Shelves.policy(plan.reload)))
  }

  private func plan(_ family: WidgetFamily, now: Date) -> BackupPlan {
    WidgetPlanner.backup(shelf: Shelves.contents(), progress: Shelves.folder?.uploadProgress(), family: Shelves.name(family), now: now)
  }

  /// What the gallery shows: the mockup's 2,341 of 2,353.
  static func sample(_ family: WidgetFamily) -> BackupPlan {
    let now = Shelves.millis(Date())
    let backup = ShelfBackup(total: 2353, done: 2341, waiting: 12, state: .idle, lastUploadAt: now - 240_000)
    let shelf = Shelf(writtenAt: now, account: "sample", backup: backup)
    return WidgetPlanner.backup(shelf: .ready(shelf), progress: nil, family: Shelves.name(family), now: Date())
  }
}

struct BackupWidget: Widget {
  var body: some WidgetConfiguration {
    StaticConfiguration(kind: WidgetKinds.backup, provider: BackupProvider()) { entry in
      BackupView(entry: entry).containerBackground(.background, for: .widget)
    }
    .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular, .accessoryInline])
    // Of this phone: nothing to say on a Mac.
    .disfavoredLocations([.iPhoneWidgetsOnMac], for: [.systemSmall, .systemMedium, .accessoryCircular, .accessoryInline])
    .configurationDisplayName("widget_backup_title")
    .description("widget_backup_description")
  }
}

/// Control Center's and the lock screen's: opens the backup sheet with a run started.
struct BackupControl: ControlWidget {
  static let kind = "backup-now"

  var body: some ControlWidgetConfiguration {
    StaticControlConfiguration(kind: Self.kind) {
      ControlWidgetButton(action: OpenGalleryIntent(.backup)) {
        Label(Shelves.text("widget_backup_now"), systemImage: "icloud.and.arrow.up")
      }
    }
    .displayName("widget_backup_now")
    .description("widget_backup_description")
  }
}

// MARK: Drawing

/// The mockup's red, for a paused or failed backup.
private let alertRed = Color(red: 0xE0 / 255, green: 0x45 / 255, blue: 0x3A / 255)

struct BackupView: View {
  let entry: BackupEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let message = entry.plan.message {
        messageView(message)
      } else {
        switch family {
        case .systemMedium: medium
        case .accessoryCircular: circular
        case .accessoryInline: inline
        default: small
        }
      }
    }
    .widgetURL(entry.plan.link?.url)
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
  }

  private var plan: BackupPlan { entry.plan }
  private var tint: Color { plan.alert ? alertRed : .accentColor }

  private func messageView(_ message: WidgetMessage) -> some View {
    VStack(spacing: 8) {
      Image(systemName: "icloud").font(.title2).widgetAccentable()
      Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
    }
    .padding()
  }

  private var small: some View {
    VStack(spacing: 0) {
      BackupRing(plan: plan, tint: tint, radius: 34, width: 8)
      if let title = plan.title {
        SaidText(title).font(.system(size: 15, weight: .semibold)).foregroundStyle(plan.alert ? alertRed : .primary).lineLimit(1)
          .minimumScaleFactor(0.7).padding(.top, 6)
      }
      if let detail = plan.detail {
        SaidText(detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2).multilineTextAlignment(.center)
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }

  private var medium: some View {
    HStack(spacing: 16) {
      BackupRing(plan: plan, tint: tint, radius: 48, width: 9)
      VStack(alignment: .leading, spacing: 3) {
        if let title = plan.title {
          SaidText(title).font(.system(size: 17, weight: .bold)).foregroundStyle(plan.alert ? alertRed : .primary).lineLimit(1)
            .minimumScaleFactor(0.7)
        }
        detailLine
        if let action = plan.action {
          let label = Label { SaidText(action) } icon: { Image(systemName: "icloud.and.arrow.up") }.font(.system(size: 13, weight: .semibold))
          // A link, not the intent: a widget's button runs an intent without bringing the app forward, and Back up now has
          // to show the sheet. Off, the sheet is where it is turned on.
          Link(destination: (plan.state == "off" ? ShelfLink.backup : ShelfLink.backUpNow).url ?? GalleryTarget.backup.url) {
            label.padding(.horizontal, 12).padding(.vertical, 6).background(Capsule().fill(tint)).foregroundStyle(.white)
          }
          .padding(.top, 10)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
    }
  }

  /// "2,341 of 2,353 backed up · 4 min ago", or the reason.
  @ViewBuilder
  private var detailLine: some View {
    if let detail = plan.detail {
      let ago = plan.time.flatMap { _ in plan.alert || plan.state == "off" ? nil : timeAgo }
      Text(verbatim: [Said.text(detail, now: now), ago].compactMap(\.self).joined(separator: " · "))
        .font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2)
    }
  }

  @Environment(\.widgetNow) private var now

  private var timeAgo: String? {
    guard let time = plan.time else { return nil }
    let formatter = RelativeDateTimeFormatter()
    formatter.locale = Shelves.locale
    formatter.dateTimeStyle = .named
    formatter.unitsStyle = .short
    return formatter.localizedString(for: min(Date(timeIntervalSince1970: Double(time) / 1000), now), relativeTo: now)
  }

  private var circular: some View {
    ZStack {
      AccessoryWidgetBackground()
      Gauge(value: Double(plan.percent ?? 0), in: 0...100) {
        Image(systemName: "icloud")
      } currentValueLabel: {
        Text(plan.percent.map { "\($0)" } ?? "–")
      }
      .gaugeStyle(.accessoryCircularCapacity)
      .accessibilityLabel(plan.label.map { Said.text($0, now: now) } ?? "")
    }
    .privacySensitive()
  }

  private var inline: some View {
    Group {
      if let inline = plan.inline {
        Label { SaidText(inline) } icon: { Image(systemName: plan.alert ? "exclamationmark.icloud" : "icloud") }
      }
    }
    .privacySensitive()
  }
}

/// The ring and its percentage; red with an alert.
struct BackupRing: View {
  let plan: BackupPlan
  let tint: Color
  let radius: CGFloat
  let width: CGFloat
  @Environment(\.widgetNow) private var now

  var body: some View {
    ZStack {
      Circle().stroke(Color.secondary.opacity(0.2), lineWidth: width)
      Circle()
        .trim(from: 0, to: Double(plan.percent ?? 0) / 100)
        .stroke(tint, style: StrokeStyle(lineWidth: width, lineCap: .round))
        .rotationEffect(.degrees(-90))
        .widgetAccentable()
      Group {
        if let percent = plan.percent { Text(Double(percent) / 100, format: .percent) } else { Text(verbatim: "–") }
      }
        .font(.system(size: radius * 0.42, weight: .bold)).monospacedDigit()
        .foregroundStyle(plan.alert ? alertRed : .primary)
        .minimumScaleFactor(0.5)
    }
    .frame(width: radius * 2, height: radius * 2)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(plan.label.map { Said.text($0, now: now) } ?? "")
  }
}
