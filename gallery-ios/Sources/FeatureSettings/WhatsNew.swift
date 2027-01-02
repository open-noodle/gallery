import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// A card of What's new.
struct Highlight: Hashable, Identifiable, Sendable {
  let id: String
  let title: StringKey
  let body: StringKey
  /// Stands in for the Flutter app's screenshot, which is not in this app.
  let symbol: String
  /// What the server must have for it; the dialog leaves it out elsewhere.
  var needs: Capability?
}

/// What's new: the batch of `feature_message_gallery.model.dart`, shown once as a dialog and always in settings.
public enum WhatsNew {
  /// The release the batch was written for. Bump it only with a new batch, never downward: a lower one is never shown to
  /// whoever saw a higher one.
  public static let release = "6.1.0"

  static let highlights = [
    Highlight(id: "person-picture", title: S.person_picture_title, body: S.person_picture_body, symbol: "person.crop.circle", needs: .sharedSpaces),
    Highlight(id: "person-search", title: S.person_search_title, body: S.person_search_body, symbol: "magnifyingglass"),
    Highlight(id: "place-search", title: S.place_search_title, body: S.place_search_body, symbol: "mappin.and.ellipse"),
    // Not on Android, whose library lists every frame of a burst.
    Highlight(id: "burst-backup", title: S.burst_backup_title, body: S.burst_backup_body, symbol: "square.stack.3d.down.right"),
    Highlight(id: "backup-pictures", title: S.backup_pictures_title, body: S.backup_pictures_body, symbol: "icloud.and.arrow.up"),
    Highlight(id: "large-duplicates", title: S.large_duplicates_title, body: S.large_duplicates_body, symbol: "square.on.square"),
    Highlight(id: "faster-map", title: S.faster_map_title, body: S.faster_map_body, symbol: "map"),
    Highlight(id: "country-names", title: S.country_names_title, body: S.country_names_body, symbol: "globe"),
    // Not on Android, which never had these problems.
    Highlight(id: "ios-fixes", title: S.ios_fixes_title, body: S.ios_fixes_body, symbol: "wrench.and.screwdriver"),
  ]

  /// The cards of the dialog on this server; the page in settings lists them all, as on Android.
  static func highlights(on server: Capabilities) -> [Highlight] {
    highlights.filter { $0.needs.map(server.contains) ?? true }
  }

  /// Whether the dialog shows now; marks the batch seen either way. A fresh sign-in has nothing to catch up on, so it only
  /// marks (`login_form.dart`); nor has a fresh install, which has no mark at all, whichever way it comes to the photos.
  @discardableResult
  public static func decide(_ settings: AppSettingsPort, signedInNow: Bool) -> Bool {
    let seen = settings.value.whatsNewSeen
    guard isNewer(release, than: seen) else { return false }
    // An older build than the one that wrote it leaves it, or the newer batch would show again.
    settings.change { $0.whatsNewSeen = release }
    return seen != nil && !signedInNow && !highlights.isEmpty
  }

  /// A seen release that cannot be read counts as none, so the batch shows once rather than never.
  static func isNewer(_ release: String, than seen: String?) -> Bool {
    guard let mine = parts(release) else { return false }
    guard let seen, let theirs = parts(seen) else { return true }
    return theirs.lexicographicallyPrecedes(mine)
  }

  private static func parts(_ text: String) -> [Int]? {
    let parts = text.split(separator: ".", omittingEmptySubsequences: false).map { Int($0) }
    guard parts.count == 3, parts.allSatisfy({ ($0 ?? -1) >= 0 }) else { return nil }
    return parts.compactMap(\.self)
  }
}

private struct HighlightCard: View {
  let highlight: Highlight
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      RoundedRectangle(cornerRadius: Corner.medium, style: .continuous)
        .fill(.quaternary)
        .frame(height: 160)
        .overlay { Image(systemName: highlight.symbol).font(.system(size: 56)).foregroundStyle(accent.color) }
        .accessibilityHidden(true)
      Text(tr(highlight.title)).font(.headline).accessibilityAddTraits(.isHeader)
      Text(tr(highlight.body)).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
    }
  }
}

/// The page in settings.
struct WhatsNewScreen: View {
  @Environment(\.strings) private var tr

  var body: some View {
    List {
      Section {
        ForEach(WhatsNew.highlights) { HighlightCard(highlight: $0).padding(.vertical, 8) }
      } footer: {
        Text(tr(S.whats_new_version, ["version": .text(WhatsNew.release)]))
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.whats_new))
    .inlineTitle()
  }
}

/// The dialog, once per batch: skip, or next until the last.
public struct WhatsNewSheet: View {
  private let highlights: [Highlight]
  @State private var page = 0
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss

  public init(server: Capabilities) { highlights = WhatsNew.highlights(on: server) }

  private var isLast: Bool { page >= highlights.count - 1 }

  public var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 20) {
          VStack(alignment: .leading, spacing: 4) {
            Text(tr(S.whats_new)).font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
            Text(tr(S.whats_new_version, ["version": .text(WhatsNew.release)])).foregroundStyle(.secondary)
          }
          if highlights.indices.contains(page) { HighlightCard(highlight: highlights[page]) }
        }
        .padding()
        .frame(maxWidth: 520)
        .frame(maxWidth: .infinity)
      }
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          if !isLast { Button(tr(S.skip), systemImage: "xmark", role: .cancel) { dismiss() }.accessibilityIdentifier("whats-new-skip") }
        }
        ToolbarItem(placement: .confirmationAction) {
          Button(tr(isLast ? S.ok : S.next), role: .confirm) { if isLast { dismiss() } else { page += 1 } }
            .accessibilityIdentifier("whats-new-next")
        }
      }
    }
  }
}
