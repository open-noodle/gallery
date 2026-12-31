import CoreAPI
import CoreModel
import CoreREST
import FeatureActions
import Foundation
import GalleryStrings
import SwiftUI
import Synchronization
import UIDesign
import UIKit
import UIMotion
import UITimeline
import UserNotifications

/// The actions over the bundled library, with a server that answers when and as the launch arguments say:
/// -latency 0.4 -refuse 1 -unreachable 1 -offline 1 -surface trash -prepare 3 -readOnly 1. -notify 1: the downloads are told in
/// notifications as the app tells them, after asking for permission as backup would.
@MainActor final class Acting {
  let actions: PhotoActions
  let selection: SelectionModel
  let flights = Flights()
  let toasts = Toasts()
  let downloads: DownloadsModel
  let screen: WindowScreen
  private let window: ToastWindow
  private let server: BenchServer
  /// The pages that other slices would open.
  var openDownloads: () -> Void = {}

  init(_ viewing: Viewing, _ o: Options) {
    let t = viewing.timeline
    server = BenchServer(t, o) { [weak viewing] in viewing?.done($0, favorite: $1) }
    let loads = BenchDownloads.make()
    var ports = ActionPorts(library: viewing, mutations: server, share: BenchShare(o.prepare), downloads: loads)
    ports.user = { RemoteId(high: 1, low: 1) }
    ports.capabilities = { Capabilities(o.noTrash ? [] : [.trash], loaded: true) }
    ports.isOffline = { o.offline }
    ports.isReadOnly = { o.readOnly }
    ports.webAddress = { "https://demo.opennoodle.de" }
    actions = PhotoActions(ports, toasts: toasts, strings: t.model.strings)
    actions.feel = { Haptics.shared.play($0) }
    let place = ActionPlace(ActionSurface.named(o.surface))
    selection = SelectionModel(t.model, actions, flights, place: place)
    screen = WindowScreen(strings: t.model.strings) { [weak t] in t?.model.view?.window }
    screen.actions = actions
    actions.screen = screen
    let notify = UserDefaults.standard.bool(forKey: "notify")
    downloads = DownloadsModel(loads, notices: notify ? SystemDownloadNotices(strings: t.model.strings) : nil)
    if notify { Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) } }
    window = ToastWindow(toasts, strings: t.model.strings)
    actions.hooks.openURL = { [toasts] in toasts.say($0.absoluteString) }
    actions.hooks.upload = { [toasts] in toasts.say("upload \($0.count)") }
    actions.hooks.addTo = { [toasts] rows, _, _, done in
      done()
      toasts.say("Picker for \(rows.count)")
    }
    actions.hooks.setProfilePicture = { _ in try await Task.sleep(for: .seconds(0.6)) }
    actions.hooks.picture = { row in
      let k = viewing.state.withLock { $0.account }.source(row.ref.row)
      return Fixtures.url(k, big: true).flatMap { UIImage(contentsOfFile: $0.path)?.cgImage }
    }
    viewing.services.items = ActionItems.make(actions) { place } + [
      ViewerItem(.action(.viewInTimeline), S.view_in_timeline, symbol: "photo.on.rectangle.angled", needsServer: false) { _, s in s.close() }
    ]
    t.model.badges = place.surface != .trash
    t.model.selectable = !o.readOnly
    Task { [downloads] in await downloads.run() }
  }

  func attach() {
    window.attach(to: selection.grid.view?.window?.windowScene)
    selection.grid.view?.photoActions = { [weak selection] in selection?.tileActions($0) ?? [] }
  }
}

extension ActionSurface {
  static func named(_ name: String) -> ActionSurface { allCases.first { "\($0)" == name } ?? .photos }
}

/// Takes what is asked, late, and shows it in the list.
private final class BenchServer: AssetMutations {
  private let timeline: Timeline
  private let latency: Double
  private let refuses: Bool
  private let unreachable: Bool
  private let onFavorite: @MainActor (Set<RowKey>, Bool) -> Void

  init(_ timeline: Timeline, _ o: Options, onFavorite: @escaping @MainActor (Set<RowKey>, Bool) -> Void) {
    self.timeline = timeline
    self.onFavorite = onFavorite
    latency = o.latency
    refuses = o.refuse
    unreachable = o.unreachable
  }

  func start(_ mutation: Mutation) -> Task<MutationResult, Never> {
    Task { @MainActor [timeline, latency, refuses, unreachable, onFavorite] in
      try? await Task.sleep(for: .seconds(latency))
      func failed(_ ids: [RemoteId], _ error: AppError) -> MutationResult {
        MutationResult(failed: Dictionary(ids.map { ($0, error) }) { a, _ in a }, error: error)
      }
      if unreachable { return failed(mutation.assets, .unreachable) }
      // A refusal is of every third photo, or of the only one.
      let no = refuses ? mutation.assets.enumerated().filter { $0.offset % 3 == 0 }.map(\.element) : []
      let yes = mutation.assets.filter { !no.contains($0) }
      let keys = Set(yes.map { RowKey(low: Int64(bitPattern: $0.low)) })
      var undo: Mutation?
      switch mutation {
      case let .favorite(_, on):
        timeline.favorite(keys, on)
        onFavorite(keys, on)
      case .archive:
        timeline.hide(keys, true)
        undo = .unarchive(yes)
      case .unarchive:
        timeline.hide(keys, timeline.isArchive)
        undo = .archive(yes)
      case .trash:
        timeline.hide(keys, true)
        undo = .restore(yes)
      case .restore:
        timeline.hide(keys, timeline.isTrash)
        undo = .trash(yes)
      case .lock, .deleteForGood: timeline.hide(keys, true)
      case .unlock:
        timeline.hide(keys, true)
        undo = .lock(yes)
      case .stack, .unstack, .setStackCover, .removeCopies, .deleteDevicePhotos: break
      }
      var result = MutationResult(done: yes, undo: yes.isEmpty ? nil : undo)
      // The copies on this device, as `SyncedMutations` reports them: the system's question is always answered yes, or no with
      // `-declinesLock 1` (asked after the server has locked them).
      switch mutation {
      case .trash, .deleteForGood: result.copiesDeleted = yes.isEmpty ? 0 : mutation.copies.count
      case .lock:
        let declines = UserDefaults.standard.bool(forKey: "declinesLock")
        result.copiesDeleted = declines ? 0 : mutation.copies.count
        result.copiesKept = declines ? mutation.copies.count : 0
      default: break
      }
      if !no.isEmpty {
        result.failed = Dictionary(no.map { ($0, AppError.forbidden) }) { a, _ in a }
        result.error = .forbidden
      }
      return result
    }
  }
}

/// The bundled files, after a while.
private struct BenchShare: ShareFiles {
  let seconds: Double
  init(_ seconds: Double) { self.seconds = seconds }

  func prepare(_ photos: [ViewerRow], _: ShareQuality, progress: @escaping @Sendable (Double) -> Void) async throws -> [SharedFile] {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("share-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    do {
      for k in 0..<20 where seconds > 0 {
        progress(Double(k) / 20)
        try await Task.sleep(for: .seconds(seconds / 20))
      }
    } catch {
      try? FileManager.default.removeItem(at: folder)
      throw error
    }
    return photos.compactMap { row in
      guard let from = Bundle.main.resourceURL.map({ $0.appendingPathComponent("fx/m/\(row.name)") }),
            FileManager.default.fileExists(atPath: from.path)
      else { return Self.any(folder, row) }
      let to = folder.appendingPathComponent(row.name)
      try? FileManager.default.copyItem(at: from, to: to)
      return SharedFile(url: to)
    }
  }

  private static func any(_ folder: URL, _ row: ViewerRow) -> SharedFile? {
    let to = folder.appendingPathComponent("\(row.ref.row.low).jpg")
    let image = UIGraphicsImageRenderer(size: CGSize(width: 300, height: 200)).jpegData(withCompressionQuality: 0.8) { c in
      UIColor.systemTeal.setFill()
      c.fill(CGRect(x: 0, y: 0, width: 300, height: 200))
    }
    return (try? image.write(to: to)).map { SharedFile(url: to) }
  }

  func discard(_ files: [SharedFile]) { for file in files { try? FileManager.default.removeItem(at: file.url) } }
  func sweep() {}
}

/// The real downloads, with files that come slowly and a photo library that keeps nothing. Every fourth is refused.
enum BenchDownloads {
  struct Slow: FileSource {
    func part(_: [String], query _: [(String, [String])], from start: Int64) async throws -> FilePart {
      let sent = Mutex(Int(start))
      return FilePart(total: 100_000, start: start, next: {
        try await Task.sleep(for: .milliseconds(90))
        return sent.withLock { done in
          guard done < 100_000 else { return nil }
          done += 4_000
          return Data(count: 4_000)
        }
      })
    }
  }

  final class Nowhere: PhotoSaver {
    private let count = Mutex(0)
    func mayAdd() async -> Bool { true }
    func save(_: SavedMedia, name _: String) async throws -> DeviceKey? {
      let n = count.withLock { n in
        n += 1
        return n
      }
      if n % 4 == 0 { throw SaveError.noSpace }
      return nil
    }
  }

  struct Quiet: AppLog {
    func write(_: LogLevel, _: String, _: String, _: (any Error)?) {}
    func setLevel(_: LogLevel) {}
    func read(limit _: Int) async -> [String] { [] }
    func export(about _: [String]) async -> Data { Data() }
    func clear() async {}
  }

  static func make() -> PhotoDownloads {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("downloads-\(UUID().uuidString)")
    let downloads = PhotoDownloads(folder, saver: Nowhere(), log: Quiet(), onSaved: { _ in }) { _ in Slow() }
    Task { await downloads.begin(Session(account: AccountKey(userId: RemoteId(high: 1, low: 1), local: "bench"), generation: 1)) }
    return downloads
  }
}
