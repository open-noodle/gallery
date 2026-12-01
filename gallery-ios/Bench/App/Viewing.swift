import AVFoundation
import CoreAPI
import CoreModel
@_spi(Bench) import FeatureViewer
import GalleryImages
import GalleryStrings
import SwiftUI
import Synchronization
import UIKit
import UIMotion
import UITimeline

/// The viewer over the bundled library, with everything another slice brings as a stand-in.
@MainActor final class Viewing: ViewerLibrary, ViewerPictures, ViewerVideos {
  let timeline: Timeline
  let surface: TimelineSurface
  private(set) var services: ViewerServices!
  private(set) var readiness: ViewerReadiness!
  private(set) weak var open: ViewerController?
  nonisolated let state: Mutex<State>
  private let options: Options

  struct State: Sendable {
    let account: Account
    var favorites: [RowKey: Bool] = [:]
    var days: [RowKey: Int32] = [:]
    var offline = false
    var slow = 0.0
  }

  init(_ t: Timeline, _ o: Options) {
    timeline = t
    options = o
    surface = TimelineSurface(t.model)
    state = Mutex(State(account: t.account, offline: o.offline, slow: o.loads))
    let s = ViewerServices(
      library: self, pictures: self, videos: self, strings: t.model.strings, words: t.model.words)
    services = s
    s.isOffline = { o.offline }
    s.settings = {
      var v = ViewerSettings()
      v.tapToNavigate = o.tapToNavigate
      v.autoplay = !o.stillVideos
      return v
    }
    s.isReadOnly = { o.readOnly }
    s.context = { row, tile in
      var c = ViewerServices.plain(row, tile)
      c.isOwner = true
      c.origin = o.kind == "trash" ? .trash : o.kind == "locked" ? .locked : .other
      c.isInLockedView = o.kind == "locked"
      return c
    }
    s.items = stand()
    readiness = ViewerReadiness(surface, s.rows)
    if o.slow > 0 { ViewerController.slowness = o.slow }
    if o.reduced { ViewerController.motion = MotionPolicy(reduced: true) }
  }

  func show(_ key: RowKey, _ rect: CGRect?) {
    guard open == nil, let window = timeline.model.view?.window else { return }
    let kind: ViewerSurfaceKind = options.kind == "trash" ? .trash : options.kind == "locked" ? .locked : .normal
    let v = ViewerController(services, over: surface, at: key, from: rect, kind: kind)
    v.onClosed = { [weak self] _ in self?.open = nil }
    open = v
    ViewerPresenter.present(v, in: window)
  }

  /// What 16 to 18 will register.
  private func stand() -> [ViewerItem] {
    func item(
      _ id: ViewerItemID, _ title: StringKey, _ symbol: String, server: Bool = true, red: Bool = false, on: StringKey? = nil,
      isOn: @escaping @MainActor (ViewerSubject) -> Bool = { _ in false },
      _ f: @escaping @MainActor (ViewerSubject, any ViewerStage) -> Void = { _, _ in }
    ) -> ViewerItem {
      ViewerItem(id, title, symbol: symbol, needsServer: server, isDestructive: red, isOn: isOn, onTitle: on, perform: f)
    }
    return [
      item(.action(.share), S.share, "square.and.arrow.up", server: false),
      item(.favorite, S.to_favorite, "heart", on: S.unfavorite, isOn: { [weak self] s in self?.isFavorite(s) ?? false }) {
        [weak self] s, stage in
        guard let self else { return }
        let on = !isFavorite(s)
        state.withLock { $0.favorites[s.key] = on }
        Haptics.shared.play(.toggle)
        if on { stage.celebrate() }
        open?.refresh()
      },
      item(.addTo, S.add_to, "rectangle.stack.badge.plus"), item(.action(.archive), S.archive, "archivebox"),
      item(.action(.delete), S.delete, "trash", red: true) { [weak self] s, stage in
        stage.send(to: .action(.delete))
        self?.timeline.remove(s.key)
      },
      item(.action(.restoreTrash), S.restore, "arrow.uturn.backward"),
      item(.action(.download), S.download, "arrow.down.circle"),
      item(.action(.viewInTimeline), S.view_in_timeline, "photo.on.rectangle.angled", server: false) { _, stage in stage.close() }
    ]
  }

  private func isFavorite(_ s: ViewerSubject) -> Bool { state.withLock { $0.favorites[s.key] } ?? s.row?.isFavorite ?? false }

  // MARK: the library

  nonisolated private func make(_ key: RowKey) -> ViewerRow? {
    let (account, day) = state.withLock { ($0.account, $0.days[key]) }
    let k = account.source(key), fx = Fixtures.photos[k]
    let n = Int(key.low)
    let flags = n < account.flags.count ? Int(account.flags[n]) : Account.Bits.remote
    let remote = flags & Account.Bits.remote != 0, local = flags & Account.Bits.local != 0 || !remote
    guard
      let ref = AssetRef(
        row: key, remote: remote ? RemoteId(high: 7, low: UInt64(bitPattern: key.low)) : nil,
        device: local ? DeviceKey("\(key.low)") : nil)
    else { return nil }
    let days = Int64(day ?? (n < account.day.count ? account.day[n] : Int32(Account.today)))
    let wall = days * 86_400_000 + Int64(fx.minute) * 60_000
    var row = ViewerRow(ref: ref, createdAt: wall)
    row.localDateTime = wall
    row.isVideo = fx.video
    row.motion = fx.motion ? RemoteId(high: 8, low: UInt64(k)) : nil
    row.width = fx.width
    row.height = fx.height
    row.durationMs = fx.ms > 0 ? Int64(fx.ms) : nil
    row.name = fx.file
    row.owner = RemoteId(high: 1, low: 1)
    row.isFavorite = flags & Account.Bits.favorite != 0
    row.stack = fx.burst.isEmpty ? nil : RemoteId(high: 9, low: UInt64(bitPattern: key.low))
    row.thumbHash = fx.hash.map { Data($0) }
    return row
  }

  nonisolated func row(_ key: RowKey) async throws -> ViewerRow? { make(key) }

  nonisolated func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> {
    let row = make(key)
    return AsyncThrowingStream { $0.yield(row) }
  }

  nonisolated func facts(_ key: RowKey) async throws -> PhotoFacts? {
    let fx = Fixtures.photos[state.withLock { $0.account }.source(key)]
    var f = PhotoFacts()
    f.description = fx.desc
    f.city = fx.city
    f.country = fx.country
    f.make = fx.make
    f.model = fx.model
    f.lens = fx.lens
    f.fNumber = fx.f
    f.focalLength = fx.mm
    f.exposureTime = fx.exp
    f.iso = fx.iso
    f.fileSize = fx.bytes > 0 ? Int64(fx.bytes) : nil
    f.latitude = fx.lat
    f.longitude = fx.lon
    return f
  }

  /// The cover is the photo itself; the others have keys of their own, below those of photos.
  nonisolated func stack(_ id: RemoteId) async throws -> [ViewerRow] {
    let key = RowKey(low: Int64(bitPattern: id.low))
    guard let cover = make(key) else { return [] }
    let burst = Fixtures.photos[state.withLock { $0.account }.source(key)].burst
    return [cover]
      + burst.compactMap { k in
        let member = RowKey(high: 1, low: Int64(k))
        guard let ref = AssetRef(row: member, remote: RemoteId(high: 10, low: UInt64(k))) else { return nil }
        var row = cover
        row.ref = ref
        row.stack = id
        row.width = Fixtures.photos[k].width
        row.height = Fixtures.photos[k].height
        row.name = Fixtures.photos[k].file
        row.thumbHash = Fixtures.photos[k].hash.map { Data($0) }
        return row
      }
  }

  nonisolated func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { nil }

  // MARK: pictures and videos

  nonisolated private func source(_ key: RowKey) -> Int {
    key.high == 1 ? Int(key.low) : state.withLock { $0.account }.source(key)
  }

  nonisolated func pictures(_ row: ViewerRow, box: CGSize) -> AsyncStream<PictureStep> {
    let k = source(row.ref.row), (offline, wait) = state.withLock { ($0.offline, $0.slow) }
    let (stream, out) = AsyncStream.makeStream(of: PictureStep.self)
    let task = Task.detached(priority: .userInitiated) {
      if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
      if offline, row.ref.device == nil {
        out.yield(.missing(.notHere))
      } else if let url = Fixtures.url(k, big: true) {
        let file = PictureFile(url)
        let long = PictureFile.long(file.info?.ratio ?? 1, in: box)
        if let i = file.decode(long: long, hdr: true) { out.yield(.picture(i, file: file, place: .preview)) }
      }
      out.finish()
    }
    out.onTermination = { _ in task.cancel() }
    return stream
  }

  nonisolated func video(_ row: ViewerRow) async -> PlayableVideo? {
    guard let url = Fixtures.root?.appendingPathComponent("v/\(source(row.ref.row)).mp4"),
      FileManager.default.fileExists(atPath: url.path),
      !(state.withLock { $0.offline } && row.ref.device == nil)
    else { return nil }
    return PlayableVideo(AVURLAsset(url: url))
  }
}
