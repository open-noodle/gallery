import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Synchronization

/// Which picture a small copy is of: the photo, wherever it lies, and the version of its content.
struct SquareId: Hashable, Sendable {
  let high: Int64
  let low: Int64

  init(high: Int64, low: Int64) {
    self.high = high
    self.low = low
  }

  /// Nil for what is kept nowhere.
  init?(_ photo: PhotoPicture) {
    if photo.isLocked { return nil }
    var sum = StableHash()
    sum.add(photo.version)
    if let remote = photo.ref.remote {
      high = Int64(bitPattern: remote.high)
      sum.add(Int64(bitPattern: remote.low))
    } else if let device = photo.ref.device {
      high = 0
      sum.add(device.localIdentifier.utf8)
    } else {
      return nil
    }
    low = sum.value
  }
}

/// Small copies of pictures as they are in memory, so that a screen of a thousand photos is there without decoding one. A fixed
/// number of `slots` of 64 by 64 pixels in one file; a second one says whose each is. One process, any thread, blocking.
///
/// The files are a cache the system may remove at any time. Each slot has a checksum over its owner and its pixels, so one cut short
/// by a crash, or overwritten while it was read, is a miss. What was not used since it was last passed by goes first.
final class SquareStore: Sendable {
  private struct State {
    var known: [SquareId: Int] = [:]
    var owners: [SquareId?]
    var wasUsed: [Bool]
    var next = 0
    var isOpen = false
    var files: Files?
  }

  /// Closed with the last one who reads.
  private final class Files: Sendable {
    let data: Int32, index: Int32
    init?(_ folder: URL) {
      data = open(folder.appendingPathComponent("squares").path, O_RDWR | O_CREAT, 0o600)
      index = open(folder.appendingPathComponent("squares.index").path, O_RDWR | O_CREAT, 0o600)
      if data < 0 || index < 0 {
        close(data)
        close(index)
        return nil
      }
    }
    deinit {
      close(data)
      close(index)
    }
  }

  static let side = SmallSquares.side
  static let bytes = side * side * 4
  private static let entry = 32
  /// Its end is the version. Squares of version 1 may hold the detail of 20 pixels.
  private static let magic: Int64 = 0x5175_6172_6500_0002

  /// Nil for a store that keeps nothing: the locked folder's.
  private let folder: URL?
  private let slots: Int
  private let state: Mutex<State>

  static var nowhere: SquareStore { SquareStore(nil, slots: 1) }

  init(_ folder: URL?, slots: Int = 8_192) {
    self.folder = folder
    self.slots = slots
    state = Mutex(State(owners: Array(repeating: nil, count: slots), wasUsed: Array(repeating: false, count: slots)))
  }

  func contains(_ id: SquareId) -> Bool {
    state.withLock { state in
      ready(&state)
      return state.known[id] != nil
    }
  }

  func get(_ id: SquareId) -> CGImage? {
    let found = state.withLock { state -> (Int, Files)? in
      ready(&state)
      guard let slot = state.known[id], let files = state.files else { return nil }
      state.wasUsed[slot] = true
      return (slot, files)
    }
    guard let (slot, files) = found, let context = Bitmap.context(Self.side, Self.side), let pixels = context.data else { return nil }
    var entry = [Int64](repeating: 0, count: Self.entry / 8)
    let isWhole = pread(files.data, pixels, Self.bytes, off_t(slot * Self.bytes)) == Self.bytes
      && pread(files.index, &entry, Self.entry, off_t(slot * Self.entry)) == Self.entry
    guard isWhole, entry[3] == Self.magic, entry[2] == Self.checksum(id, pixels) else {
      state.withLock { state in
        guard state.known[id] == slot else { return }
        state.known[id] = nil
        state.owners[slot] = nil
      }
      return nil
    }
    return context.makeImage()
  }

  /// `square` is drawn smaller if it has to be.
  func put(_ id: SquareId, _ square: CGImage) {
    if contains(id) { return }
    guard let context = Bitmap.context(Self.side, Self.side), context.bytesPerRow == Self.side * 4, let pixels = context.data
    else { return }
    context.interpolationQuality = .medium
    context.draw(square, in: CGRect(x: 0, y: 0, width: Self.side, height: Self.side))
    state.withLock { state in
      guard state.known[id] == nil, let files = state.files else { return }
      let slot = free(&state)
      if let old = state.owners[slot] { state.known[old] = nil }
      state.owners[slot] = nil
      // Nobody finds it before it is whole.
      let none = [Int64](repeating: 0, count: Self.entry / 8)
      let entry = [id.high, id.low, Self.checksum(id, pixels), Self.magic]
      guard pwrite(files.index, none, Self.entry, off_t(slot * Self.entry)) == Self.entry,
        pwrite(files.data, pixels, Self.bytes, off_t(slot * Self.bytes)) == Self.bytes,
        pwrite(files.index, entry, Self.entry, off_t(slot * Self.entry)) == Self.entry
      else {
        // The disk is full: without its files it is an empty cache.
        forget(&state)
        return
      }
      state.owners[slot] = id
      state.known[id] = slot
      state.wasUsed[slot] = false
    }
  }

  func clear() {
    state.withLock { state in
      forget(&state)
      state.isOpen = false
      guard let folder else { return }
      for name in ["squares", "squares.index"] { try? FileManager.default.removeItem(at: folder.appendingPathComponent(name)) }
    }
  }

  /// Found by nobody any more, and its pixels overwritten: a photo that was locked since.
  func remove(_ id: SquareId) {
    state.withLock { state in
      ready(&state)
      guard let slot = state.known.removeValue(forKey: id), let files = state.files else { return }
      state.owners[slot] = nil
      let none = [Int64](repeating: 0, count: Self.entry / 8)
      _ = pwrite(files.index, none, Self.entry, off_t(slot * Self.entry))
      let blank = [UInt8](repeating: 0, count: Self.bytes)
      _ = pwrite(files.data, blank, Self.bytes, off_t(slot * Self.bytes))
    }
  }

  /// A slot nobody has, or the next one that was not used since it was passed.
  private func free(_ state: inout State) -> Int {
    for _ in 0..<slots * 2 {
      let slot = state.next
      state.next = (state.next + 1) % slots
      if state.owners[slot] == nil || !state.wasUsed[slot] { return slot }
      state.wasUsed[slot] = false
    }
    return state.next
  }

  private func ready(_ state: inout State) {
    guard !state.isOpen else { return }
    state.isOpen = true
    guard let folder else { return }
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    guard let files = Files(folder) else { return }
    state.files = files
    var entries = [Int64](repeating: 0, count: slots * Self.entry / 8)
    let read = pread(files.index, &entries, slots * Self.entry, 0)
    var last = -1
    for slot in 0..<max(0, read / Self.entry) where entries[slot * 4 + 3] == Self.magic {
      let id = SquareId(high: entries[slot * 4], low: entries[slot * 4 + 1])
      if state.known.updateValue(slot, forKey: id) == nil {
        state.owners[slot] = id
        last = slot
      } else {
        // Another slot has it. One of them is enough.
        state.known[id] = state.owners.firstIndex(of: id)
      }
    }
    state.next = (last + 1) % slots
  }

  private func forget(_ state: inout State) {
    state.files = nil
    state.known = [:]
    state.owners = Array(repeating: nil, count: slots)
    state.wasUsed = Array(repeating: false, count: slots)
    state.next = 0
  }

  private static func checksum(_ id: SquareId, _ pixels: UnsafeMutableRawPointer) -> Int64 {
    var sum = UInt64(bitPattern: id.high) &* 0x9E37_79B9_7F4A_7C15 ^ UInt64(bitPattern: id.low)
    for word in UnsafeRawBufferPointer(start: pixels, count: bytes).bindMemory(to: UInt64.self) {
      sum = (sum ^ word) &* 0xBF58_476D_1CE4_E5B9
      sum ^= sum >> 31
    }
    return Int64(bitPattern: sum)
  }
}
