import Foundation
import Observation

/// Rows kept free at the front for photos taken while the app runs.
let HEAD = 64

/// A list of photos some screen shows: rows of the store, newest first. Immutable; a change makes a new one.
final class Library {
  let store: Store
  let rows: [Int32]
  let day: [Int32]
  let color: [RGB]
  let month: [Int32] // year * 12 + month - 1

  init(_ store: Store, _ rows: [Int32]) {
    self.store = store
    self.rows = rows
    var day = [Int32](repeating: 0, count: rows.count), month = day
    var color = [RGB](repeating: 0, count: rows.count)
    var last = Int.min, lastMonth = 0
    for i in 0..<rows.count {
      let r = Int(rows[i]), d = Int(store.day[r])
      day[i] = Int32(d)
      color[i] = Fixtures.colors[Int(store.src[r])]
      if d != last {
        last = d
        let c = Day.civil(d)
        lastMonth = c.y * 12 + c.m - 1
      }
      month[i] = Int32(lastMonth)
    }
    self.day = day
    self.color = color
    self.month = month
  }

  var size: Int { rows.count }
  func uid(_ i: Int) -> Int { Int(rows[i]) }
  func src(_ i: Int) -> Int { Int(store.src[Int(rows[i])]) }
  func fx(_ i: Int) -> Fx { Fixtures.photos[src(i)] }
  func flags(_ i: Int) -> Int { Int(store.flags[Int(rows[i])]) }
  func minute(_ i: Int) -> Int { Int(store.minute[Int(rows[i])]) }

  /// Where a row of the store sits in this list, or -1. Rows of one list keep the store's order.
  func find(_ uid: Int) -> Int {
    var lo = 0, hi = rows.count - 1
    while lo <= hi {
      let m = (lo + hi) / 2, v = Int(rows[m])
      if v == uid { return m }
      if v < uid { lo = m + 1 } else { hi = m - 1 }
    }
    return -1
  }
}

enum Surface: Hashable {
  case photos, favorites, archive, trash, locked, videos, recent, device
  case album(Int), space(Int), person(Int), place(String), memory(String, Int, Int)

  var title: String {
    switch self {
    case .photos: "Photos"
    case .favorites: "Favorites"
    case .archive: "Archive"
    case .trash: "Trash"
    case .locked: "Locked Folder"
    case .videos: "Videos"
    case .recent: "Recently Added"
    case .device: "On This Device"
    case .album(let k): Fixtures.albums[k].name
    case .space(let k): Fixtures.spaces[k].name
    case .person(let k): Fixtures.people[k].name
    case .place(let c): c
    case .memory(let n, _, _): n
    }
  }

  var hero: Bool {
    switch self {
    case .album, .space, .person, .place, .memory: true
    default: false
    }
  }
}

/// The whole fake account, newest first. Flags change; rows never move.
@Observable final class Store {
  @ObservationIgnored var src: [Int32]
  @ObservationIgnored var day: [Int32]
  @ObservationIgnored var minute: [Int32]
  @ObservationIgnored var flags: [Int32]
  @ObservationIgnored var space: [Int8]
  @ObservationIgnored var event: [Int32]
  @ObservationIgnored var uploadAt: [Int: Double] = [:]
  @ObservationIgnored var uploadedAt: [Int: Double] = [:]
  @ObservationIgnored private var taken = 0
  @ObservationIgnored var albumExtra: [Int: Set<Int>] = [:]
  @ObservationIgnored var albumLess: [Int: Set<Int>] = [:]
  @ObservationIgnored var spaceExtra: [Int: Set<Int>] = [:]
  @ObservationIgnored var spaceLess: [Int: Set<Int>] = [:]

  /// Bumped by every change, so screens know to ask again.
  private(set) var version = 0

  init(src: [Int32], day: [Int32], minute: [Int32], flags: [Int32], space: [Int8], event: [Int32]) {
    self.src = src
    self.day = day
    self.minute = minute
    self.flags = flags
    self.space = space
    self.event = event
  }

  var size: Int { src.count }
  func photo(_ r: Int) -> Fx { Fixtures.photos[Int(src[r])] }
  func has(_ r: Int, _ f: Int) -> Bool { Int(flags[r]) & f != 0 }

  /// What this phone holds when the server cannot be reached. 0 only its hash, 1 thumbnail, 2 preview, 3 the original.
  func held(_ r: Int) -> Int {
    if has(r, Flags.local) { return 3 }
    switch ((UInt32(truncatingIfNeeded: r) &* 2_654_435_761) >> 7) % 10 {
    case 0...3: return 2
    case 4...6: return 1
    default: return 0
    }
  }

  /// A new photo from the camera: the newest row there is, on this phone only.
  func take() -> Int {
    if taken >= HEAD { return -1 }
    let r = HEAD - 1 - taken
    taken += 1
    let pool = Fixtures.photos.filter { !$0.extra && $0.cluster >= 10 && !$0.video }
    let now = Calendar.current.dateComponents([.hour, .minute], from: Date())
    src[r] = Int32(pool[(taken * 37) % pool.count].k)
    day[r] = Int32(Day.today)
    minute[r] = Int32(now.hour! * 60 + now.minute!)
    flags[r] = Int32(Flags.local)
    version += 1
    return r
  }

  func waiting() -> [Int] { (0..<HEAD).filter { !has($0, Flags.gone | Flags.trashed | Flags.remote) } }

  func change(_ rows: some Sequence<Int>, _ f: (Int) -> Int) {
    for r in rows { flags[r] = Int32(f(Int(flags[r]))) }
    version += 1
  }

  func touch() { version += 1 }

  private func rows(_ max: Int = .max, _ ok: (Int) -> Bool) -> Library {
    var out: [Int32] = []
    out.reserveCapacity(size)
    for r in 0..<size where ok(r) {
      out.append(Int32(r))
      if out.count == max { break }
    }
    return Library(self, out)
  }

  private func alive(_ r: Int) -> Bool { !has(r, Flags.trashed | Flags.locked | Flags.gone) }
  private func shown(_ r: Int) -> Bool { !has(r, Flags.trashed | Flags.locked | Flags.archived | Flags.gone) }

  /// Each album is one trip: the newest event of its cluster.
  @ObservationIgnored private lazy var albumEvent: [Int: Int] = {
    var out: [Int: Int] = [:]
    for a in Fixtures.albums {
      out[a.k] = (0..<size).first { event[$0] >= 0 && photo($0).cluster == a.cluster }.map { Int(event[$0]) } ?? -1
    }
    return out
  }()

  func inAlbum(_ r: Int, _ a: Int) -> Bool {
    if albumLess[a]?.contains(r) == true { return false }
    if albumExtra[a]?.contains(r) == true { return true }
    if event[r] >= 0 && Int(event[r]) == albumEvent[a] { return true }
    let c = Fixtures.albums[a].cluster
    return r >= HEAD && event[r] < 0 && c >= 11 && photo(r).cluster == c && r % 9 == 0
  }

  func inSpace(_ r: Int, _ s: Int) -> Bool {
    if spaceLess[s]?.contains(r) == true { return false }
    return Int(space[r]) == s || spaceExtra[s]?.contains(r) == true
  }

  func view(_ s: Surface, shownAs: Int = 0) -> Library {
    switch s {
    case .photos: rows { shown($0) && (shownAs == 0 || (shownAs == 1 ? !has($0, Flags.others) : space[$0] >= 0)) }
    case .favorites: rows { alive($0) && has($0, Flags.favorite) }
    case .archive: rows { alive($0) && has($0, Flags.archived) }
    case .trash: rows { has($0, Flags.trashed) && !has($0, Flags.gone) }
    case .locked: rows { has($0, Flags.locked) && !has($0, Flags.trashed | Flags.gone) }
    case .videos: rows { shown($0) && photo($0).video }
    case .recent: rows(400) { shown($0) && $0 % 5 != 2 }
    case .device: rows { shown($0) && has($0, Flags.local) }
    case .album(let k): rows { alive($0) && inAlbum($0, k) }
    case .space(let k): rows { shown($0) && inSpace($0, k) }
    case .person(let k): rows { shown($0) && photo($0).people.contains(k) }
    case .place(let c): rows { shown($0) && photo($0).city == c }
    case .memory(_, let a, let b): rows { $0 >= a && $0 < b && shown($0) }
    }
  }

  /// About eight years: five trips a year, each one cluster, and everyday photos between them.
  static func normal(_ photos: Int) -> Store {
    let n = photos + HEAD
    var rnd = Rng(s: 20_261_201)
    let decks = Fixtures.clusters.indices.map { c in Fixtures.photos.filter { $0.cluster == c && !$0.extra }.map(\.k) }
    var piles = decks.map { _ in [Int]() }
    func deal(_ c: Int) -> Int {
      if piles[c].isEmpty { piles[c] = decks[c].shuffled(using: &rnd) }
      return piles[c].removeLast()
    }
    var src = [Int32](repeating: 0, count: n), day = src, minute = src, flags = src
    var space = [Int8](repeating: -1, count: n), event = [Int32](repeating: -1, count: n)
    let today = Day.today
    var d = today, i = HEAD, ev = 0, trip = 0, untilTrip = 9, tripDays = 0, tripCluster = 0
    for k in 0..<HEAD {
      day[k] = Int32(today)
      flags[k] = Int32(Flags.gone)
    }
    while i < n {
      let onTrip = tripDays > 0
      let k = onTrip ? 9 + rnd.int(12) : [1, 2, 2, 3, 4, 6, 9][rnd.int(7)]
      let home = rnd.int(3) == 0 ? 11 : 12
      let c0 = onTrip ? tripCluster : (rnd.int(5) == 0 ? 10 : home)
      var picks: [Int] = []
      for _ in 0..<k {
        let stray = onTrip && rnd.int(11) == 0
        let mate = c0 == 12 && rnd.int(6) == 0
        picks.append(deal(stray ? 12 : mate ? 11 : c0))
      }
      var times: [Int] = []
      for p in picks {
        let m = Fixtures.photos[p].minute
        let base = (390...1380).contains(m) ? m : 560 + rnd.int(600)
        times.append(base.clamped(390, 1400) + rnd.int(40) - 20)
      }
      times.sort(by: >)
      for (j, p) in picks.enumerated() where i < n {
        src[i] = Int32(p)
        day[i] = Int32(d)
        minute[i] = Int32(times[j])
        event[i] = onTrip ? Int32(ev) : -1
        let c = Fixtures.photos[p].cluster, age = today - d, h = rnd.int(100)
        let both = Flags.local | Flags.remote
        var f = age < 4 && h < 45 ? Flags.local : (age < 400 && h < 78) || h < 14 ? both : Flags.remote
        if rnd.int(17) == 0 { f |= Flags.favorite }
        if let s = Fixtures.spaces.first(where: { $0.clusters.contains(c) }), f & Flags.remote != 0, rnd.int(100) < 38 {
          space[i] = Int8(s.k)
          if rnd.int(3) == 0 { f = (f & ~Flags.local) | Flags.remote | Flags.others }
        }
        if f & Flags.others == 0 && f & Flags.remote != 0 {
          switch rnd.int(260) {
          case 0...3: f |= Flags.archived
          case 4...5: f = (f | Flags.trashed) & ~Flags.favorite
          case 6: f |= Flags.locked
          default: break
          }
        }
        flags[i] = Int32(f)
        i += 1
      }
      if onTrip {
        tripDays -= 1
        d -= 1
        if tripDays == 0 {
          ev += 1
          untilTrip = 35 + rnd.int(55)
        }
      } else {
        let gap = 1 + rnd.int(4)
        d -= gap
        untilTrip -= gap
        if untilTrip <= 0 {
          tripCluster = trip % 11
          trip += 1
          tripDays = 4 + rnd.int(4)
        }
      }
    }
    return Store(src: src, day: day, minute: minute, flags: flags, space: space, event: event)
  }

  /// Scale test, spread like the Android benchmarks. Every row still loads and decodes on its own.
  static func big(_ photos: Int) -> Store {
    let n = photos + HEAD
    let own = Fixtures.photos.filter { !$0.extra }.map(\.k)
    var days = [Int32](repeating: 0, count: n), src = days, minute = days, flags = days
    var d = Day.today, left = 0
    var seed: UInt32 = 12345
    for i in 0..<n {
      if i >= HEAD {
        if left == 0 {
          seed = seed &* 1_103_515_245 &+ 12345
          let r = Int((seed >> 16) & 0x7fff)
          left = r % 11 == 0 ? 120 + r % 180 : 2 + r % 22
          d -= 1 + (r % 7 == 0 ? 2 : 0)
        }
        left -= 1
      }
      days[i] = Int32(d)
      let k = own[(abs(i - HEAD) * 7919) % own.count]
      src[i] = Int32(k)
      minute[i] = Int32(Fixtures.photos[k].minute)
      let f = i < HEAD ? Flags.gone : i < HEAD + 40 ? Flags.local : i % 23 == 0 ? Flags.remote | Flags.favorite : Flags.remote | Flags.local
      flags[i] = Int32(f)
    }
    return Store(src: src, day: days, minute: minute, flags: flags, space: [Int8](repeating: -1, count: n), event: [Int32](repeating: -1, count: n))
  }
}
