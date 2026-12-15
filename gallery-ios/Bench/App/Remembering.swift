import AVFoundation
import CoreAPI
import CoreModel
import FeatureMemories
import GalleryImages
import GalleryStrings
import SwiftUI
import UIMotion
import UITimeline

/// Memories over the bundled library, made as the prototype makes them: photos from around this day of earlier years. Launch
/// arguments: -memories 1 (lane and list), -memstate local|failed|empty|saved|slow|none|video (the first memory opens on a landscape video), -memopen N, -reduced 1.
@MainActor @Observable final class Remembering {
  static let isOn = UserDefaults.standard.bool(forKey: "memories")
  let model: MemoriesModel
  /// What "View in timeline" found.
  private(set) var visited = ""
  @ObservationIgnored private(set) var lane: MemoryLaneView?
  @ObservationIgnored private weak var grid: GridView?
  @ObservationIgnored private let isRightToLeft: Bool

  init(_ t: Timeline, _ o: Options) {
    isRightToLeft = o.rtl
    let account = t.account, state = UserDefaults.standard.string(forKey: "memstate") ?? ""
    var all = state == "empty" ? [] : Self.memories(account)
    if state == "long" { all = all.map { Self.longer($0) } }
    if state == "video" { all = Self.videoFirst(account, all) }
    let source = FixedMemories(all, failsAfter: state == "failed" || state == "local" ? 0 : nil)
    let pictures = MemoryPictures { facts, purpose, side in
      if state == "none" { throw ImageError.unavailable }
      if state == "slow" { try await Task.sleep(for: .seconds(2)) }
      let k = account.source(facts.ref.row)
      let found = await Task.detached(priority: .userInitiated) { () -> CGImage? in
        guard let url = Fixtures.real ? Fixtures.url(k, big: side > 400) : nil else { return nil }
        // The prototype's two sizes.
        return Bitmap.decode(url, short: purpose == .card ? 900 : 1400)
      }.value
      guard let found else { throw ImageError.missing }
      return found
    }
    var ports = MemoryPorts(state == "failed" ? FixedMemories([], failsAfter: 0) : source, pictures, strings: t.model.strings)
    ports.video = { photo in
      guard state != "offline" else { return nil }
      let url = Fixtures.root?.appendingPathComponent("v/\(account.source(photo.facts.ref.row)).mp4")
      return url.flatMap { FileManager.default.fileExists(atPath: $0.path) ? MemoryVideo(AVURLAsset(url: $0)) : nil }
    }
    var show: (MemoryDestination) -> Void = { _ in }
    ports.showInTimeline = { show($0) }
    // Share does nothing here; the heart remembers what it was set to.
    ports.share = { _ in }
    var hearts: Set<MemoryPhoto> = []
    ports.isFavorite = { hearts.contains($0) }
    ports.setFavorite = { photo, on in
      if on { hearts.insert(photo) } else { hearts.remove(photo) }
      return true
    }
    if o.reduced { MemoryViewController.motion = MotionPolicy(reduced: true) }
    model = MemoriesModel(ports)
    show = { [weak self, weak t] to in
      guard let self, let t, case let .photos(key) = to, let i = t.index.find(key) else { return }
      visited = "\(key.low)"
      t.model.go(.all)
      t.model.view?.jump(i)
    }
    // A lane that comes or goes is put in or taken out by whoever knows the grid: nothing else redraws it.
    model.onLane = { [weak self] _ in if let self, let grid { place(grid) } }
    Task { [model] in await model.run() }
  }

  /// As the app will (`PhotosTab.lane`).
  func place(_ view: GridView) {
    grid = view
    if model.lane.isEmpty { return view.banner = nil }
    let lane = lane ?? MemoryLaneView(model, isRightToLeft: isRightToLeft)
    self.lane = lane
    view.bannerHeight = MemoryLaneView.height
    view.banner = lane
  }

  private static func memories(_ account: Account) -> [Memory] {
    let hidden = Account.Bits.trashed | Account.Bits.locked | Account.Bits.archived
    let today = Day.civil(Account.today)
    return (1...7).compactMap { years in
      let day = Day.from(today.y - years, today.m, min(today.d, 28))
      let rows = (64..<account.src.count).filter { abs(Int(account.day[$0]) - day) <= 5 && Int(account.flags[$0]) & hidden == 0 }
      guard rows.count >= 4, let first = rows.first, let last = rows.last else { return nil }
      let wide = rows.first { Fixtures.photos[Int(account.src[$0])].ratio > 1.1 && !Fixtures.photos[Int(account.src[$0])].video } ?? first
      // The oldest first, no photo twice, and what is on the card opens it.
      var seen = Set<Int32>()
      var list = (first...last).reversed().filter {
        Int(account.flags[$0]) & (hidden | Account.Bits.gone) == 0 && seen.insert(account.src[$0]).inserted
      }
      if let k = list.firstIndex(where: { account.src[$0] == account.src[wide] }) { list.insert(list.remove(at: k), at: 0) }
      return Memory(
        id: RemoteId(high: 1, low: UInt64(years)), kind: .onThisDay, data: Data(#"{"year":\#(today.y - years)}"#.utf8), isSaved: years % 3 == 0,
        memoryAt: Int64(day) * 86_400_000, photos: list.prefix(24).map { photo(account, $0) }
      )
    }
  }

  private static func photo(_ account: Account, _ row: Int) -> MemoryPhoto {
    let fx = Fixtures.photos[Int(account.src[row])], at = Int64(account.day[row]) * 86_400_000 + Int64(fx.minute) * 60_000
    let facts = PhotoFacts(
      ref: AssetRef(row: RowKey(low: Int64(row)), remote: RemoteId(high: 2, low: UInt64(row)))!, kind: fx.video ? .video : .image,
      createdAt: at, width: Int(fx.ratio * 1000), height: 1000, milliseconds: fx.video ? Int64(fx.ms) : nil, thumbHash: fx.hash, city: fx.city)
    return MemoryPhoto(facts, localDateTime: at)
  }

  /// The first memory starts on a landscape video (issue 1422).
  private static func videoFirst(_ account: Account, _ all: [Memory]) -> [Memory] {
    guard let first = all.first,
      let row = (0..<account.src.count).first(where: { Fixtures.photos[Int(account.src[$0])].video && Fixtures.photos[Int(account.src[$0])].ratio > 1.1 })
    else { return all }
    guard let memory = Memory(
      id: first.id, kind: first.kind, data: first.data, isSaved: first.isSaved, memoryAt: first.memoryAt,
      photos: [photo(account, row)] + first.photos)
    else { return all }
    return [memory] + all.dropFirst()
  }

  /// A birthday with a name that takes three lines, and a day with more photos than marks fit.
  private static func longer(_ memory: Memory) -> Memory {
    Memory(
      id: memory.id, kind: .birthday, data: Data(#"{"year":1995,"personName":"Amelia Josephine Montgomery Vanderbilt"}"#.utf8),
      memoryAt: memory.memoryAt, photos: (0..<40).flatMap { _ in memory.photos }) ?? memory
  }
}

/// What lies over the shell, and the list in the Library's place.
struct RememberingOverlay: View {
  let remembering: Remembering
  var body: some View {
    MemoryOverlay(remembering.model)
    Text(remembering.visited).font(.system(size: 4)).foregroundStyle(.clear).allowsHitTesting(false).accessibilityIdentifier("visited")
  }
}
