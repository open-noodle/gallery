import CoreGraphics
import Foundation
import ImageIO
import Synchronization
import UniformTypeIdentifiers

/// What may be decoded. A server, or whoever shares a photo through it, chooses the bytes: a small file may stand for a picture
/// that takes gigabytes or many seconds (on Android an interlaced PNG kept a thread busy for 21 s).
struct DecodeLimits: Sendable {
  /// Of the file.
  var bytes: Int
  /// Pixels of what can be read smaller than it is: JPEG, HEIC, AVIF and the like.
  var pixels: Int
  /// Pixels of what has to be read whole, however small it is drawn.
  var wholePixels: Int
  /// What a server's own thumbnails and previews may be.
  var types: Set<String>

  /// The server makes these itself, so they are small. A panorama's preview is long.
  static let thumbnail = DecodeLimits(bytes: 4 << 20, pixels: 40_000_000, wholePixels: 16_000_000, types: made)
  static let preview = DecodeLimits(bytes: 32 << 20, pixels: 100_000_000, wholePixels: 50_000_000, types: made)
  /// A photo of today's phones has 200 million pixels.
  static let original = DecodeLimits(bytes: 256 << 20, pixels: 400_000_000, wholePixels: 120_000_000, types: made.union(taken))

  private static let made: Set<String> = [
    "public.jpeg", "public.png", "org.webmproject.webp", "com.google.webp", "public.heic", "public.heif", "public.avif",
    "com.compuserve.gif", "public.jpeg-xl",
  ]
  private static let taken: Set<String> = ["public.tiff", "com.microsoft.bmp", "public.jpeg-2000"]
}

/// Pictures from bytes, off the main thread, at the size they are drawn in.
enum Decode {
  /// No texture is longer.
  static let longest = 8_192

  /// The shorter side is `side` pixels, or what the picture has; `isSquare` takes the middle of it. The first frame of what moves.
  static func picture(_ data: Data, side: Int, isSquare: Bool, _ limits: DecodeLimits) throws(ImageError) -> CGImage {
    guard !data.isEmpty, data.count <= limits.bytes,
      let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
      let type = CGImageSourceGetType(source) as String?, isAllowed(type, limits), CGImageSourceGetCount(source) > 0,
      let found = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
      let width = found[kCGImagePropertyPixelWidth] as? Int, let height = found[kCGImagePropertyPixelHeight] as? Int,
      width > 0, height > 0
    else { throw .undecodable }
    let (pixels, overflows) = width.multipliedReportingOverflow(by: height)
    guard !overflows, pixels <= (isReadWhole(type) ? limits.wholePixels : limits.pixels) else { throw .undecodable }
    let short = min(width, height), long = max(width, height)
    // Of a square only the shorter side counts, so a strip of a panorama is not read longer than a texture may be.
    let scale = min(1, Double(side) / Double(short))
    let wanted = min(Int((Double(long) * scale).rounded(.up)), isSquare ? longest * 4 : longest)
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: max(1, wanted),
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
      kCGImageSourceDecodeRequest: kCGImageSourceDecodeToSDR,
    ]
    guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { throw .undecodable }
    // A file cut short is drawn to where it ends, and the rest is gray.
    switch CGImageSourceGetStatusAtIndex(source, 0) {
    case .statusComplete: break
    default: throw .undecodable
    }
    guard isSquare else { return image }
    guard let square = Bitmap.square(image, side) else { throw .undecodable }
    return square
  }

  private static func isAllowed(_ type: String, _ limits: DecodeLimits) -> Bool {
    if limits.types.contains(type) { return true }
    // What cameras call their own.
    return limits.types.contains("public.tiff") && UTType(type)?.conforms(to: .rawImage) == true
  }

  private static func isReadWhole(_ type: String) -> Bool {
    ["public.png", "com.compuserve.gif", "com.microsoft.bmp", "public.tiff", "org.webmproject.webp", "com.google.webp", "public.jpeg-xl"]
      .contains(type)
  }
}

/// Where pictures are decoded: a few at a time, on threads of their own, and none for longer than `patience`. What takes longer is
/// given up by whoever waits. Its thread goes on to its end, which cannot be stopped, and another takes its place meanwhile.
@_spi(Bench) public final class DecodeQueue: Sendable {
  private final class Job: Sendable {
    let work: @Sendable () -> Void
    let giveUp: @Sendable () -> Void
    /// 1 when it was given up, 2 when it ended. Changed under the queue's lock.
    let phase = Atomic(0)

    init(work: @escaping @Sendable () -> Void, giveUp: @escaping @Sendable () -> Void) {
      self.work = work
      self.giveUp = giveUp
    }
  }

  private struct State {
    var waiting: [Job] = []
    var running = 0
    var stuck = 0
  }

  private let width: Int
  private let patience: Double
  private let queue = DispatchQueue(label: "de.opennoodle.gallery.decode", qos: .userInitiated, attributes: .concurrent)
  private let state = Mutex(State())

  /// More than these at once are somebody's intent, and then pictures come slowly.
  private static let mostStuck = 4

  @_spi(Bench) public init(width: Int = 3, patience: Double = 6) {
    self.width = width
    self.patience = patience
  }

  var running: Int { state.withLock { $0.running } }
  var stuck: Int { state.withLock { $0.stuck } }

  /// Throws `ImageError.undecodable` when it takes too long. One that was cancelled before it began never begins.
  @_spi(Bench) public func run<T: Sendable>(_ body: @escaping @Sendable () throws -> T) async throws -> T {
    let answer = Answer<T>()
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { caller in
        guard answer.wait(caller) else { return }
        start(Job(
          work: { if answer.isWanted { answer.finish(Result { try autoreleasepool { try body() } }) } },
          giveUp: { answer.finish(.failure(ImageError.undecodable)) }
        ))
      }
    } onCancel: {
      answer.finish(.failure(CancellationError()))
    }
  }

  private func start(_ job: Job) {
    let isFree = state.withLock { state in
      if state.running < width {
        state.running += 1
        return true
      }
      state.waiting.append(job)
      return false
    }
    if isFree { begin(job) }
  }

  private func begin(_ job: Job) {
    let timer = DispatchWorkItem { self.late(job) }
    queue.asyncAfter(deadline: .now() + patience, execute: timer)
    queue.async {
      job.work()
      timer.cancel()
      self.ended(job)
    }
  }

  private func late(_ job: Job) {
    let next = state.withLock { state -> Job? in
      guard job.phase.load(ordering: .relaxed) == 0, state.stuck < Self.mostStuck else { return nil }
      job.phase.store(1, ordering: .relaxed)
      state.stuck += 1
      return Self.next(&state)
    }
    job.giveUp()
    if let next { begin(next) }
  }

  private func ended(_ job: Job) {
    let next = state.withLock { state -> Job? in
      if job.phase.exchange(2, ordering: .relaxed) == 1 {
        state.stuck -= 1
        return nil
      }
      return Self.next(&state)
    }
    if let next { begin(next) }
  }

  /// The newest of those that wait takes the place, which is free otherwise.
  private static func next(_ state: inout State) -> Job? {
    if let job = state.waiting.popLast() { return job }
    state.running -= 1
    return nil
  }

  /// Answers one caller once.
  private final class Answer<T: Sendable>: Sendable {
    private struct State {
      var caller: CheckedContinuation<T, any Error>?
      var result: Result<T, any Error>?
    }

    private let state = Mutex(State())

    /// False when it was cancelled before.
    func wait(_ caller: CheckedContinuation<T, any Error>) -> Bool {
      let early = state.withLock { state -> Result<T, any Error>? in
        if state.result == nil { state.caller = caller }
        return state.result
      }
      if let early { caller.resume(with: early) }
      return early == nil
    }

    var isWanted: Bool { state.withLock { $0.result == nil } }

    func finish(_ result: Result<T, any Error>) {
      let caller = state.withLock { state -> CheckedContinuation<T, any Error>? in
        guard state.result == nil else { return nil }
        state.result = result
        defer { state.caller = nil }
        return state.caller
      }
      caller?.resume(with: result)
    }
  }
}
