import AVFoundation
import CoreAPI
import CoreGraphics
import CoreModel
import FeatureCleanup
import GalleryImages
import Foundation
import GalleryStrings
import SwiftUI
import Synchronization
import UIKit

/// Cleanup (39) over a server in memory, as the launch arguments say: -latency 0.4 -refuse 1 (every commit refused)
/// -unreachable 1 (no calendar) -offline 1 -trashOff 1 -spaces 1 (every photo is in a space) -cleanupVideo PATH -page cleanup|cleanup-rewind|
/// cleanup-blurry|cleanup-screenshots|cleanup-space_hogs|cleanup-bursts|cleanup-duplicates|cleanup-year.
@MainActor final class Cleaning {
  let feature: CleanupFeature
  let page: String

  init(_ acting: Acting?, _ strings: Strings, _ o: Options) {
    let d = UserDefaults.standard
    let server = BenchCleanup(
      latency: o.latency, refuse: o.refuse, unreachable: d.bool(forKey: "unreachable"), spaces: d.bool(forKey: "spaces"))
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("bench-cleanup")
    let trashOn = !d.bool(forKey: "trashOff"), online = LiveValue.fixed(!o.offline)
    let ports = CleanupPorts(
      server: server, figures: server, store: CleanupFileStore(folder: folder), user: { "bench" },
      support: { .supported(CleanupCalendar(days: [], daysReviewed: 0, streak: 0)) }, trashEnabled: { trashOn },
      isOnline: { online.value }, online: CleanupPorts.online(online), picture: { asset, size in BenchCleanup.picture(asset, size) },
      // -cleanupVideo PATH: every video of the bench plays that file.
      video: { _ in UserDefaults.standard.string(forKey: "cleanupVideo").map { PlayableVideo(AVURLAsset(url: URL(fileURLWithPath: $0))) } },
      loadPrefs: { UserDefaults.standard.string(forKey: "cleanupPrefs") },
      savePrefs: { UserDefaults.standard.set($0, forKey: "cleanupPrefs") })
    feature = CleanupFeature(ports, strings: strings)
    feature.hooks.say = { [weak acting] text, undo in acting?.toasts.say(text, undo: undo) }
    feature.hooks.openInLibrary = { [weak acting] asset in acting?.toasts.say("Open \(asset.fileName)") }
    feature.hooks.showDay = { [weak acting] day in acting?.toasts.say("Search \(day.year)-\(day.month)-\(day.day)") }
    page = o.page
  }
}

/// The overview as a tab of the bench, opened at the page the launch arguments name.
struct CleanupStandIn: View {
  let cleaning: Cleaning
  @State private var path: [CleanupRoute] = []

  var body: some View {
    NavigationStack(path: $path) {
      OverviewScreen(cleaning.feature).cleanupDestinations(cleaning.feature)
    }
    .onAppear {
      let page = cleaning.page.replacingOccurrences(of: "cleanup-", with: "")
      if page == "rewind" {
        path = [.rewind(monthDay: CoreModel.monthDay(cleaning.feature.ports.today()))]
      } else if page == "year" {
        path = [.year]
      } else if let queue = CleanupQueue(rawValue: page) {
        path = [.queue(queue)]
      }
    }
  }
}

/// A server in memory: today's date over six years, every queue, bursts and duplicates, a trash.
final class BenchCleanup: CleanupServer, CleanupFigures {
  struct State {
    var reviewed: Set<Int> = [301, 302, 1225]
    var trashed: Set<String> = []
    var kept: Set<String> = []
    var dismissed: Set<String> = []
    var trashBytes: Double = 3_400_000
  }

  let latency: Double, refuse: Bool, unreachable: Bool, spaces: Bool
  private let state = Mutex(State())

  init(latency: Double, refuse: Bool, unreachable: Bool, spaces: Bool) {
    self.latency = latency
    self.refuse = refuse
    self.unreachable = unreachable
    self.spaces = spaces
  }

  private func wait() async throws {
    try await Task.sleep(for: .seconds(latency))
    if unreachable { throw AppError.unreachable }
  }

  static let today = CleanupPorts.today(in: .autoupdatingCurrent)
  static let cities = ["Lisbon", "Porto", "Berlin", nil, "Kyoto"]

  static func asset(_ id: String, _ n: Int, year: Int = 2021, bytes: Int64 = 2_400_000, video: Bool = false) -> CleanupAsset {
    let month = today.month, day = today.day
    return CleanupAsset(
      id: id, isVideo: video, fileName: "IMG_\(1000 + n).HEIC",
      localDateTime: String(format: "%04d-%02d-%02dT%02d:%02d:00.000Z", year, month, day, 8 + n % 10, n * 7 % 60),
      width: n % 3 == 0 ? 3024 : 4032, height: n % 3 == 0 ? 4032 : 3024, duration: video ? 75 : nil, bytes: bytes + Int64(n * 13_000),
      inAlbum: n % 4 == 0, city: cities[n % cities.count], reason: [CleanupBlurReason.blurry, .dark, .bright][n % 3],
      sharpness: Double(10 + n * 7 % 90))
  }

  func calendar() async throws -> CleanupCalendar {
    try await wait()
    let reviewed = state.withLock { $0.reviewed }
    var days: [CleanupDay] = []
    for month in 1...12 {
      for day in 1...CalendarDay.lastDay(year: 2000, month: month).day {
        let key = month * 100 + day, count = (key * 37) % 23
        days.append(CleanupDay(monthDay: key, assetCount: count, wasReviewed: reviewed.contains(key)))
      }
    }
    return CleanupCalendar(days: days, daysReviewed: reviewed.count, streak: 2)
  }

  func years(_ monthDay: Int) async throws -> [CleanupYear] {
    try await wait()
    let gone = state.withLock { $0.trashed }
    return (2019...2024).reversed().map { year in
      CleanupYear(year: year, count: (0..<3).filter { !gone.contains("r\(monthDay)-\(year)-\($0)") }.count)
    }.filter { $0.count > 0 }
  }

  func photos(_ monthDay: Int, year: Int) async throws -> [CleanupAsset] {
    try await wait()
    let (gone, kept) = state.withLock { ($0.trashed, $0.kept) }
    return (0..<3).map { "r\(monthDay)-\(year)-\($0)" }.enumerated().filter { !gone.contains($0.element) }.map { n, id in
      let a = Self.asset(id, n + year, year: year)
      return kept.contains(id) ? CleanupAsset(
        id: a.id, fileName: a.fileName, localDateTime: a.localDateTime, width: a.width, height: a.height, bytes: a.bytes,
        city: a.city, kept: true) : a
    }
  }

  private func queue(_ queue: CleanupQueue) -> [CleanupAsset] {
    let gone = state.withLock { $0.trashed.union($0.kept) }
    let count = queue == .screenshots ? 18 : queue == .spaceHogs ? 9 : 140
    return (0..<count).map { n in
      Self.asset("\(queue.rawValue)-\(n)", n, year: 2018 + n % 6, bytes: queue == .spaceHogs ? 900_000_000 : 1_900_000,
                 video: queue == .spaceHogs && n % 2 == 0)
    }.filter { !gone.contains($0.id) }
  }

  private func groups(_ queue: CleanupQueue) -> [CleanupSeries] {
    let (gone, dismissed) = state.withLock { ($0.trashed.union($0.kept), $0.dismissed) }
    return (0..<(queue == .duplicates ? 6 : 12)).compactMap { g in
      let size = queue == .duplicates ? 2 + g % 2 : 3 + g % 4
      let assets = (0..<size).map { Self.asset("\(queue.rawValue)-\(g)-\($0)", g * 5 + $0, bytes: 2_000_000 + Int64($0) * 400_000) }
        .filter { !gone.contains($0.id) }
      guard assets.count >= 2, !dismissed.contains("\(queue.rawValue)-\(g)") else { return nil }
      return CleanupSeries(
        id: "\(queue.rawValue)-\(g)", assets: assets, suggested: [assets[min(1, assets.count - 1)].id],
        source: queue == .duplicates ? .duplicates : .burstId)
    }
  }

  func page(_ queue: CleanupQueue, after cursor: String?, limit: Int, _ filters: CleanupFilters) async throws -> CleanupPage {
    try await wait()
    let start = cursor.flatMap { Int($0) } ?? 0
    if queue == .bursts {
      let all = groups(.bursts), end = min(start + limit, all.count)
      return CleanupPage(items: [], groups: Array(all[min(start, end)..<end]), next: end < all.count ? "\(end)" : nil)
    }
    let all = self.queue(queue), end = min(start + limit, all.count)
    return CleanupPage(items: Array(all[min(start, end)..<end]), groups: [], next: end < all.count ? "\(end)" : nil)
  }

  func commit(_ commit: CleanupCommit) async throws -> CleanupCommitted {
    try await wait()
    if refuse { throw AppError.validation("No") }
    state.withLock {
      $0.trashed.formUnion(commit.trash)
      $0.kept.formUnion(commit.keep + commit.favorite)
      $0.trashBytes += Double(commit.trash.count) * 2_000_000
      if let day = commit.completeMonthDay { $0.reviewed.insert(day) }
    }
    return CleanupCommitted(trashed: commit.trash, favorited: commit.favorite.count, kept: commit.keep.count, skipped: [])
  }

  func lookUp(_ ids: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>) {
    try await wait()
    return (spaces ? Set(ids) : [], [])
  }

  func duplicates() async throws -> [CleanupSeries] {
    try await wait()
    return groups(.duplicates)
  }

  func resolve(_ groups: [CleanupResolve]) async throws -> Set<String> {
    try await wait()
    if refuse { throw AppError.validation("No") }
    state.withLock { s in
      for group in groups {
        s.trashed.formUnion(group.trash)
        s.dismissed.insert(group.group)
      }
    }
    return Set(groups.map(\.group))
  }

  func dismiss(_ group: String) async throws {
    try await wait()
    _ = state.withLock { $0.dismissed.insert(group) }
  }

  func stack(_ ids: [String]) async throws {
    try await wait()
    state.withLock { $0.kept.formUnion(ids) }
  }

  func restore(_ ids: [String]) async throws {
    try await wait()
    state.withLock { $0.trashed.subtract(ids) }
  }

  // MARK: Figures

  func count(_ queue: CleanupQueue, _ filters: CleanupFilters?) async throws -> CleanupCount {
    try await wait()
    if queue == .bursts || queue == .duplicates {
      let all = groups(queue)
      return CleanupCount(count: all.count, bytes: Double(all.reduce(0) { $0 + $1.bytes }) / 2)
    }
    let all = self.queue(queue)
    return CleanupCount(count: all.count, bytes: Double(all.reduce(0) { $0 + $1.bytes }), analysedPercent: queue == .blurry ? 68 : nil)
  }

  func cover(_ queue: CleanupQueue) async throws -> CleanupAsset? { self.queue(queue).first }

  func trash() async throws -> CleanupCount {
    try await wait()
    return state.withLock { CleanupCount(count: $0.trashed.count + 2, bytes: $0.trashBytes) }
  }

  func emptyTrash() async throws {
    try await wait()
    if refuse { throw AppError.validation("No") }
    state.withLock { $0.trashBytes = 0 }
  }

  func details(_ id: String) async -> CleanupPhotoDetails {
    try? await Task.sleep(for: .seconds(latency))
    return CleanupPhotoDetails(
      camera: "Fujifilm X100V", lens: "23 mm f/2", exposure: "ƒ/2.8 · 1/250 · 23 mm · ISO 400", people: ["Anna"],
      albums: id.hasSuffix("0") ? ["Holidays"] : [], place: "Lisbon, Portugal")
  }

  /// A plain picture with its id's color, so cards and tiles can be told apart.
  static func picture(_ asset: CleanupAsset, _ size: CleanupPictureSize) -> CGImage? {
    let side = size == .preview ? 600 : 120
    let wide = (asset.width ?? 1) >= (asset.height ?? 1)
    let w = wide ? side : side * 3 / 4, h = wide ? side * 3 / 4 : side
    // From the id's letters, so a photo has the same color on every run.
    let hue = CGFloat(asset.id.unicodeScalars.reduce(0) { ($0 * 31 + Int($1.value)) % 360 }) / 360
    let renderer = UIGraphicsImageRenderer(size: CGSize(width: w, height: h))
    return renderer.image { context in
      UIColor(hue: hue, saturation: 0.45, brightness: 0.8, alpha: 1).setFill()
      context.fill(CGRect(x: 0, y: 0, width: w, height: h))
      UIColor(hue: hue, saturation: 0.6, brightness: 0.55, alpha: 1).setFill()
      context.fill(CGRect(x: 0, y: h * 2 / 3, width: w, height: h / 3))
    }.cgImage
  }
}
