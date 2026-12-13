import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign

/// One line of the log, with what stood under it.
struct LogEntry: Hashable, Identifiable {
  let id: Int
  let time: String
  let level: LogLevel
  let tag: String
  let message: String
  /// The error, or the rest of a long message.
  var details: String

  /// Newest first. Lines before the first whole entry belong to one that is no longer there.
  static func read(_ lines: [String]) -> [LogEntry] {
    var entries: [LogEntry] = []
    for line in lines {
      if let match = line.wholeMatch(of: /(\d{4}-\d{2}-\d{2}T\S+) ([DIWE]) (\S+): (.*)/) {
        let level = LogLevel.allCases.first { $0.letter == String(match.output.2) } ?? .info
        entries.append(LogEntry(
          id: entries.count, time: String(match.output.1), level: level, tag: String(match.output.3), message: String(match.output.4), details: ""
        ))
      } else if var last = entries.popLast() {
        last.details += last.details.isEmpty ? line : "\n" + line
        entries.append(last)
      }
    }
    return entries.reversed()
  }

  /// In the reader's own way of writing it.
  var shownTime: String {
    (try? Date(time, strategy: .iso8601))?.formatted(date: .abbreviated, time: .standard) ?? time
  }
}

/// The app's own log, newest first, with no token or address in it.
struct LogsScreen: View {
  let log: any LogSettings
  @State private var entries: [LogEntry]?
  @State private var isClearing = false
  @Environment(\.strings) private var tr
  private static let lines = 2000

  var body: some View {
    List(entries ?? []) { entry in
      NavigationLink {
        LogDetailScreen(entry: entry)
      } label: {
        LogRow(entry: entry)
      }
    }
    .listStyle(.plain)
    .overlay {
      if entries?.isEmpty == true { ContentUnavailableView(tr(S.settings_logs_empty), systemImage: "doc.text") }
      if entries == nil { ProgressView() }
    }
    .navigationTitle(tr(S.logs))
    .inlineTitle()
    .toolbar {
      ToolbarItemGroup(placement: .primaryAction) {
        ShareLink(item: SharedText(name: "gallery-log.txt") { [log] in await log.export(about: []) }, preview: SharePreview(tr(S.logs))) {
          Label(tr(S.share_logs), systemImage: "square.and.arrow.up")
        }
        Button(tr(S.clear_all), systemImage: "trash") { isClearing = true }
          .disabled(entries?.isEmpty != false)
          .accessibilityIdentifier("clear-logs")
      }
    }
    .confirmationDialog(tr(S.clear_all), isPresented: $isClearing, titleVisibility: .visible) {
      Button(tr(S.clear_all), role: .destructive) {
        Task {
          await log.clear()
          await load()
        }
      }
    }
    .task { await load() }
    .refreshable { await load() }
  }

  private func load() async { entries = LogEntry.read(await log.read(limit: Self.lines)) }
}

private struct LogRow: View {
  let entry: LogEntry

  var body: some View {
    HStack(alignment: .firstTextBaseline) {
      Image(systemName: entry.level.symbol).foregroundStyle(entry.level.color).accessibilityLabel(entry.level.name)
      VStack(alignment: .leading) {
        Text(entry.message).font(.callout.monospaced()).lineLimit(4).environment(\.layoutDirection, .leftToRight)
        Text("\(entry.shownTime) · \(entry.tag)").font(.caption).foregroundStyle(.secondary)
      }
    }
    .accessibilityElement(children: .combine)
  }
}

struct LogDetailScreen: View {
  let entry: LogEntry
  @State private var copied = false
  @Environment(\.strings) private var tr

  var body: some View {
    List {
      Section { LabeledContent(entry.level.name, value: "\(entry.shownTime) · \(entry.tag)") }
      Section(tr(S.details)) { text(entry.message) }
      if !entry.details.isEmpty { Section(tr(S.stacktrace)) { text(entry.details) } }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.log_detail_title))
    .inlineTitle()
    .overlay(alignment: .bottom) {
      if copied {
        Text(tr(S.copied_to_clipboard)).padding().background(.regularMaterial, in: .capsule).padding()
          .task {
            AccessibilityNotification.Announcement(tr(S.copied_to_clipboard)).post()
            try? await Task.sleep(for: .seconds(2.5))
            copied = false
          }
      }
    }
  }

  @ViewBuilder private func text(_ text: String) -> some View {
    Text(text).font(.callout.monospaced()).textSelection(.enabled).environment(\.layoutDirection, .leftToRight)
    Button(tr(S.copy_to_clipboard), systemImage: "doc.on.doc") {
      copyText(text)
      copied = true
    }
  }
}

private func copyText(_ text: String) {
  #if os(iOS)
    UIPasteboard.general.string = text
  #endif
}

extension LogLevel {
  fileprivate var symbol: String {
    switch self {
    case .debug: "ant"
    case .info: "info.circle"
    case .warning: "exclamationmark.triangle"
    case .error: "exclamationmark.circle"
    }
  }

  fileprivate var color: Color {
    switch self {
    case .debug: .gray
    case .info: .blue
    case .warning: .orange
    case .error: .red
    }
  }
}
