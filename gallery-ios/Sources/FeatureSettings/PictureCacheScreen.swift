import CoreAPI
import Foundation
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign

/// What the caches of pictures hold and may hold.
public struct PictureCaches: Sendable {
  public let status: LiveValue<LibraryLoading?>
  /// In bytes, read from the disk: not on the main thread.
  public let sizes: @Sendable () async -> (thumbnails: Int, previews: Int)
  /// Bytes the system would give the app now. Nil when it does not say.
  public let free: @Sendable () -> Int?
  /// Empties both caches on the disk (29.5). What is on the screen stays until it is drawn again.
  public let clear: @Sendable () async -> Void

  public init(
    status: LiveValue<LibraryLoading?>, sizes: @escaping @Sendable () async -> (thumbnails: Int, previews: Int),
    free: @escaping @Sendable () -> Int?, clear: @escaping @Sendable () async -> Void = {}
  ) {
    self.status = status
    self.sizes = sizes
    self.free = free
    self.clear = clear
  }

  /// Bytes it freed: what both held before, less what they hold after.
  public func clearNow() async -> Int {
    let before = await sizes()
    await clear()
    let after = await sizes()
    return max(0, before.thumbnails + before.previews - after.thumbnails - after.previews)
  }
}

extension LibraryLoading {
  /// How many are here, as one sentence.
  public func count(_ tr: Strings) -> String {
    tr(S.picture_cache_here, ["here": .number(here), "total": .number(total)])
  }

  /// How it goes. Nil while there is nothing to say of it.
  public func progress(_ tr: Strings) -> String? {
    switch state {
    case .counting: tr(S.picture_cache_counting)
    case .loading: tr(S.picture_cache_loading)
    case .done: tr(S.picture_cache_done)
    case .incomplete: tr(S.picture_cache_incomplete)
    case let .resting(why):
      switch why {
      case .away: tr(S.picture_cache_rest_away)
      case .network: tr(S.picture_cache_rest_network)
      case .lowPower: tr(S.picture_cache_rest_low_power)
      case .server: tr(S.picture_cache_rest_server)
      case .full: tr(S.picture_cache_rest_full)
      }
    }
  }

  /// Everything that is true of it, short.
  public func line(_ tr: Strings) -> String {
    var parts = [count(tr)]
    if none > 0 { parts.append(tr(S.picture_cache_none, ["count": .number(none)])) }
    if let progress = progress(tr) { parts.append(progress) }
    return parts.joined(separator: " · ")
  }

  /// Worth a row of its own outside the settings: something is under way, or waits.
  public var isWorthSaying: Bool { total > 0 && state != .done && state != .counting }
}

enum PictureSize {
  /// As this device's files are counted.
  static func text(_ bytes: Int, _ locale: Locale) -> String {
    Int64(bytes).formatted(.byteCount(style: .file).locale(locale))
  }
}

/// How much of this device the pictures may take, and what they take now (13.12).
struct PictureCacheScreen: View {
  let caches: PictureCaches
  @State private var form: SettingsForm
  @State private var status: LibraryLoading?
  @State private var sizes: (thumbnails: Int, previews: Int)?
  @State private var free: Int?
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale
  @Environment(\.accent) private var accent

  init(_ settings: AppSettingsPort, caches: PictureCaches) {
    self.caches = caches
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      cache(S.picture_cache_thumbnails, \.thumbnailLimit, used: sizes?.thumbnails, status: status, id: "thumbnails")
      cache(S.picture_cache_previews, \.previewLimit, used: sizes?.previews, status: nil, id: "previews")
      Section { EmptyView() } footer: { Text(tr(S.picture_cache_footer)) }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.picture_cache_title))
    .inlineTitle()
    .task { await form.run() }
    .task { for await now in caches.status.values() { status = now } }
    .task {
      // Once a second is often enough to watch it fill.
      while !Task.isCancelled {
        let caches = caches
        sizes = await caches.sizes()
        free = await Task.detached { caches.free() }.value
        try? await Task.sleep(for: .seconds(1))
      }
    }
  }

  private func cache(
    _ title: StringKey, _ path: WritableKeyPath<AppSettings, CacheLimit> & Sendable, used: Int?, status: LibraryLoading?, id: String
  ) -> some View {
    let limit = form.value[keyPath: path].bytes
    return Section(tr(title)) {
      Picker(tr(S.picture_cache_limit), selection: form.binding(path)) {
        ForEach(CacheLimit.allCases, id: \.self) { Text(PictureSize.text($0.bytes, locale)).tag($0) }
      }
      .accessibilityIdentifier("\(id)-limit")
      if let used {
        VStack(alignment: .leading, spacing: 8) {
          ProgressView(value: min(1, Double(used) / Double(limit))).tint(accent.color).accessibilityHidden(true)
          Text(tr(S.picture_cache_used, ["used": .text(PictureSize.text(used, locale)), "limit": .text(PictureSize.text(limit, locale))]))
            .font(.footnote).foregroundStyle(.secondary)
          if let status, status.total > 0 { Text(status.line(tr)).font(.footnote).foregroundStyle(.secondary) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("\(id)-used")
        // What it may still take, of what is free now.
        if let free, limit - used > free {
          Notice(tr(S.picture_cache_more_than_free, ["free": .text(PictureSize.text(free, locale))]), .note)
        }
      }
    }
  }
}
