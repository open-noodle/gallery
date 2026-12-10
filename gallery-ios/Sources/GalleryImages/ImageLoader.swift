import CoreAPI
import CoreGraphics
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Pictures of this device's photo library. Throws `ImageError`.
public protocol DevicePictures: Sendable {
  /// The shorter side is `side` pixels, or what it has; `isSquare` takes the middle of it. With `network` it may be fetched from
  /// iCloud, with progress from 0 to 1.
  func picture(
    _ picture: DevicePicture, side: Int, isSquare: Bool, network: Bool, progress: @escaping @Sendable (Double) -> Void
  ) async throws -> CGImage
}

/// Bytes of the server's pictures. Throws `AppError`, at once while the server is known not to answer.
public typealias ServerPictures = @Sendable (ServerPicture) async throws -> Data

/// `isExact` is false for another size than asked for, shown because the server cannot be asked.
public struct LoadedImage: @unchecked Sendable {  // CGImage never changes.
  public let image: CGImage
  public let isExact: Bool
}

/// Gets pictures: from the device, the disk cache or the server, whichever `locations` puts first and has it. Cancelling a caller
/// ends what only it waited for, a request under way included.
///
/// What cannot be decoded is dropped from the cache, so a damaged file heals itself.
public final class ImageLoader: Sendable {
  private struct Fetched: Sendable {
    let data: Data
    /// There was no room for what nobody asked for.
    var isFull = false
  }

  private struct Flight {
    let id: Int
    let task: Task<Fetched, any Error>
    var waiting = 0
  }

  private struct Flights {
    var all: [String: Flight] = [:]
    var next = 0
  }

  private let server: ServerPictures
  private let device: any DevicePictures
  private let preferRemote: @Sendable () -> Bool
  private let thumbnails: DiskCache
  private let previews: DiskCache
  private let decoding: DecodeQueue
  private let fetching: Gate
  private let flights = Mutex(Flights())
  public let demand = Demand()

  /// Counts how often everything was removed.
  public let cleared = LiveValue(0)

  public convenience init(
    folder: URL, server: @escaping ServerPictures, device: any DevicePictures, preferRemote: @escaping @Sendable () -> Bool
  ) {
    self.init(
      server: server, device: device, preferRemote: preferRemote,
      thumbnails: DiskCache(folder.appendingPathComponent("thumbnails"), limit: CacheLimit.standard.bytes),
      previews: DiskCache(folder.appendingPathComponent("previews"), limit: CacheLimit.standard.bytes)
    )
  }

  init(
    server: @escaping ServerPictures, device: any DevicePictures, preferRemote: @escaping @Sendable () -> Bool, thumbnails: DiskCache,
    previews: DiskCache, decoding: DecodeQueue = DecodeQueue(), fetches: Int = 10
  ) {
    self.server = server
    self.device = device
    self.preferRemote = preferRemote
    self.thumbnails = thumbnails
    self.previews = previews
    self.decoding = decoding
    fetching = Gate(fetches)
  }

  var prefersRemote: Bool { preferRemote() }

  /// Reads the caches' folders, so that the first write does not. Takes a while.
  public func prepare() {
    thumbnails.prepare()
    previews.prepare()
  }

  /// Holds at once. Room is made in the background.
  public func setLimits(thumbnails: Int, previews: Int) {
    self.thumbnails.setLimit(thumbnails)
    self.previews.setLimit(previews)
  }

  /// Reads the folders when nobody has: not on the main thread.
  public var sizes: (thumbnails: Int, previews: Int) { (thumbnails.size, previews.size) }

  public var thumbnailLimit: Int { thumbnails.limit }

  /// Throws `ImageError` or `CancellationError`. `progress` only comes from iCloud.
  public func load(
    _ request: ImageRequest, progress: @escaping @Sendable (Double) -> Void = { _ in }
  ) async throws -> LoadedImage { try await demand.whileLoading { try await find(request, progress) } }

  private func find(_ request: ImageRequest, _ progress: @escaping @Sendable (Double) -> Void) async throws -> LoadedImage {
    var failure: ImageError?
    let places = locations(request, preferRemote: preferRemote())
    for place in places {
      do {
        return LoadedImage(image: try await load(place, request, progress), isExact: true)
      } catch is CancellationError {
        throw CancellationError()
      } catch {
        failure = ImageError(error).preferred(over: failure)
      }
    }
    // Without a server, another size is better than none.
    if failure == .unavailable || failure == .inCloud, case let .photo(photo) = request.subject,
      let asked = places.compactMap(\.server).first
    {
      for other in otherSizes(photo, asked.size) {
        if let data = cached(other), let image = try? await decoded(other, data, request) {
          return LoadedImage(image: image, isExact: false)
        }
      }
    }
    throw failure ?? .missing
  }

  enum Stored { case kept, here, full }

  /// Puts a picture of the server's on the disk, for later, where there is room for it. `used` is when it counts as used.
  func keep(_ picture: ServerPicture, used: Double) async throws -> Stored {
    guard let key = picture.cacheKey, let cache = cache(of: picture), !cache.contains(key) else { return .here }
    return try await fetched(picture, unasked: used).isFull ? .full : .kept
  }

  // MARK: What is kept of the library

  func has(_ name: DiskCache.Name) -> Bool { thumbnails.contains(name) }
  func follow(_ names: Set<DiskCache.Name>, changed: @escaping @Sendable () -> Void) { thumbnails.follow(names, changed: changed) }
  /// How many of those that are followed are on the disk.
  var kept: Int { thumbnails.present }
  func check() { thumbnails.check() }

  /// Everything kept, and everything under way that would be. Returns when nothing more can come.
  public func clear() async {
    let running = flights.withLock { flights in
      defer { flights.all = [:] }
      return flights.all.values.map(\.task)
    }
    for task in running { task.cancel() }
    for task in running { _ = await task.result }
    thumbnails.clear()
    previews.clear()
    cleared.update { $0 += 1 }
  }

  /// What was kept of a photo before it was locked (30): from now on it is kept nowhere.
  func forget(_ photo: PhotoPicture) {
    var before = photo
    before.isLocked = false
    guard let remote = photo.ref.remote else { return }
    for size in [ServerPicture.Size.thumbnail, .preview] {
      let picture = serverPicture(remote, before, size)
      if let key = picture.cacheKey { cache(of: picture)?.remove(key) }
    }
    previews.remove(ViewerServerPictures.name(remote, photo.thumbHash.map { Data($0) }))
  }

  /// The previews the viewer opened (G10), kept with the grid's under the same limit, cleared with them.
  public var viewerPreviews: any PictureStore { KeptPreviews(cache: previews) }

  /// What is on the disk, decoded here and now. For a worker thread.
  func onDisk(_ picture: ServerPicture, side: Int, isSquare: Bool) -> CGImage? {
    guard let data = cached(picture) else { return nil }
    do {
      return try Decode.picture(data, side: side, isSquare: isSquare, picture.limits)
    } catch {
      if let key = picture.cacheKey { cache(of: picture)?.remove(key) }
      return nil
    }
  }

  private func load(
    _ place: ImageLocation, _ request: ImageRequest, _ progress: @escaping @Sendable (Double) -> Void
  ) async throws -> CGImage {
    switch place {
    case let .device(picture):
      return try await device.picture(
        picture, side: request.side, isSquare: request.isSquare, network: request.mayUseCloud, progress: progress
      )
    case let .server(picture):
      if let kept = cached(picture) {
        do {
          return try await decoded(picture, kept, request)
        } catch ImageError.undecodable {
          // Damaged, and asked for again.
        }
      }
      let fetched = try await fetched(picture)
      // Nobody had asked for it when it was sent for, and now somebody has.
      if fetched.isFull, let key = picture.cacheKey { cache(of: picture)?.put(key, fetched.data) }
      return try await decoded(picture, fetched.data, request)
    }
  }

  private func cache(of picture: ServerPicture) -> DiskCache? {
    guard picture.cacheKey != nil else { return nil }
    return switch picture.size {
    case .thumbnail: thumbnails
    case .preview: previews
    case .original: nil
    }
  }

  private func cached(_ picture: ServerPicture) -> Data? { picture.cacheKey.flatMap { cache(of: picture)?.get($0) } }

  private func decoded(_ picture: ServerPicture, _ data: Data, _ request: ImageRequest) async throws -> CGImage {
    do {
      let (side, isSquare, limits) = (request.side, request.isSquare, picture.limits)
      return try await decoding.run { Kept(image: try Decode.picture(data, side: side, isSquare: isSquare, limits)) }.image
    } catch ImageError.undecodable {
      // What cannot be decoded is not kept, whoever sent it.
      if let key = picture.cacheKey { cache(of: picture)?.remove(key) }
      throw ImageError.undecodable
    }
  }

  private struct Kept: @unchecked Sendable { let image: CGImage }

  /// Those who want the same bytes share one request. It ends with the last of them.
  private func fetched(_ picture: ServerPicture, unasked used: Double? = nil) async throws -> Fetched {
    guard let key = picture.cacheKey else { return Fetched(data: try await fetch(picture)) }
    let flight = flights.withLock { flights -> Flight in
      var flight: Flight
      if let running = flights.all[key] {
        flight = running
      } else {
        flights.next += 1
        let task = Task { [self] in
          // What nobody asked for takes no place at the gate, and whoever asks for it meanwhile does not wait there either.
          let data = used == nil ? try await fetch(picture) : try await ask(picture)
          try Task.checkCancellation()
          guard let cache = cache(of: picture) else { return Fetched(data: data) }
          if let used { return Fetched(data: data, isFull: try cache.bring(key, data, used: used) == .full) }
          cache.put(key, data)
          return Fetched(data: data)
        }
        flight = Flight(id: flights.next, task: task)
      }
      flight.waiting += 1
      flights.all[key] = flight
      return flight
    }
    let isGone = Atomic(false)
    let leave: @Sendable () -> Void = { [self] in
      if isGone.exchange(true, ordering: .relaxed) { return }
      let isLast = flights.withLock { flights in
        guard var now = flights.all[key], now.id == flight.id else { return false }
        now.waiting -= 1
        flights.all[key] = now.waiting == 0 ? nil : now
        return now.waiting == 0
      }
      if isLast { flight.task.cancel() }
    }
    defer { leave() }
    do {
      return try await withTaskCancellationHandler { try await flight.task.value } onCancel: { leave() }
    } catch is CancellationError {
      // Not this caller's: the caches were cleared under it, and whoever it was for, nothing of theirs is shown any more.
      throw Task.isCancelled ? CancellationError() : ImageError.over
    }
  }

  private func fetch(_ picture: ServerPicture) async throws -> Data {
    try await fetching.through { try await ask(picture) }
  }

  private func ask(_ picture: ServerPicture) async throws -> Data {
    let data = try await server(picture)
    if data.isEmpty { throw ImageError.unavailable }
    return data
  }
}

extension ServerPicture {
  var limits: DecodeLimits {
    switch size {
    case .thumbnail: .thumbnail
    case .preview: .preview
    case .original: .original
    }
  }

  public var mediaLimit: MediaLimit {
    switch size {
    case .thumbnail: .thumbnail
    case .preview: .preview
    case .original: .original
    }
  }
}

/// Lets so many through at a time, in the order they came.
final class Gate: Sendable {
  private struct State {
    var free: Int
    var next = 0
    var waiting: [(id: Int, caller: CheckedContinuation<Void, any Error>)] = []
  }

  private let state: Mutex<State>
  init(_ width: Int) { state = Mutex(State(free: width)) }

  func through<T: Sendable>(_ body: () async throws -> T) async throws -> T {
    try await enter()
    let isOut = Atomic(false)
    let out: @Sendable () -> Void = { [self] in if !isOut.exchange(true, ordering: .relaxed) { leave() } }
    defer { out() }
    // One that was cancelled holds no place, however long it takes to end.
    return try await withTaskCancellationHandler { try await body() } onCancel: { out() }
  }

  private func enter() async throws {
    let id = state.withLock { state in
      state.next += 1
      return state.next
    }
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { caller in
        let answer = state.withLock { state -> Result<Void, any Error>? in
          if Task.isCancelled { return .failure(CancellationError()) }
          if state.free > 0 {
            state.free -= 1
            return .success(())
          }
          state.waiting.append((id, caller))
          return nil
        }
        if let answer { caller.resume(with: answer) }
      }
    } onCancel: {
      let caller = state.withLock { state in
        state.waiting.firstIndex { $0.id == id }.map { state.waiting.remove(at: $0).caller }
      }
      caller?.resume(throwing: CancellationError())
    }
  }

  private func leave() {
    let next = state.withLock { state -> CheckedContinuation<Void, any Error>? in
      if state.waiting.isEmpty {
        state.free += 1
        return nil
      }
      return state.waiting.removeFirst().caller
    }
    next?.resume()
  }
}

/// The viewer's previews in the preview cache. The cache reads and writes in place, which a preview's size allows.
private struct KeptPreviews: PictureStore {
  let cache: DiskCache

  func read(_ name: String) async -> Data? { cache.get(name) }
  func write(_ name: String, _ data: Data) async { cache.put(name, data) }
}
