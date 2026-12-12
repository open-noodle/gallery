@preconcurrency import AVFoundation
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

/// A movie made here, and a server of its bytes.
final class Movies: VideoStreams {
  static let movie = Task { try await Movies.make() }

  struct Asked: Hashable { let from: Int64, count: Int64? }
  private struct State {
    var asked: [Asked] = []
    var given = 0
    var open = 0
  }

  let data: Data
  /// What it does instead of what is asked, by the number of the request.
  let odd: @Sendable (Int, VideoPart) throws -> VideoPart
  let isRanged: Bool
  private let state = Mutex(State())

  init(_ data: Data, isRanged: Bool = true, odd: @escaping @Sendable (Int, VideoPart) throws -> VideoPart = { $1 }) {
    self.data = data
    self.isRanged = isRanged
    self.odd = odd
  }

  var asked: [Asked] { state.withLock { $0.asked } }
  var given: Int { state.withLock { $0.given } }

  func part(_ path: [String], from: Int64, count: Int64?) async throws -> VideoPart {
    let number = state.withLock { state in
      state.asked.append(Asked(from: from, count: count))
      return state.asked.count
    }
    guard from < data.count else { throw AppError.gone }
    let start = isRanged ? Int(from) : 0
    let end = isRanged ? min(data.count, count.map { start + Int($0) } ?? data.count) : data.count
    let at = Mutex(start)
    let part = VideoPart(total: Int64(data.count), start: Int64(start), isRanged: isRanged, type: "video/mp4", next: { [self] in
      let piece = at.withLock { at -> Data? in
        guard at < end else { return nil }
        let to = min(end, at + 64 * 1024)
        defer { at = to }
        return data[at..<to]
      }
      state.withLock { $0.given += piece?.count ?? 0 }
      return piece
    }, cancel: { at.withLock { $0 = end } })
    return try odd(number, part)
  }

  /// `seconds` of noise, which does not compress, at 10 pictures a second.
  static func make(seconds: Int = 3, side: Int = 320, rate: Int = 4_000_000) async throws -> Data {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("movie-\(UUID().uuidString).mp4")
    defer { try? FileManager.default.removeItem(at: url) }
    let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
      AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: side, AVVideoHeightKey: side,
      AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: rate]
    ])
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
      kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey as String: side,
      kCVPixelBufferHeightKey as String: side
    ])
    writer.add(input)
    guard writer.startWriting() else { throw writer.error ?? AppError.unreachable }
    writer.startSession(atSourceTime: .zero)
    var random = SystemRandomNumberGenerator()
    for frame in 0..<seconds * 10 {
      while !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(2)) }
      var buffer: CVPixelBuffer?
      CVPixelBufferPoolCreatePixelBuffer(nil, try #require(adaptor.pixelBufferPool), &buffer)
      let pixels = try #require(buffer)
      CVPixelBufferLockBaseAddress(pixels, [])
      let words = CVPixelBufferGetBytesPerRow(pixels) * side / 8
      let base = try #require(CVPixelBufferGetBaseAddress(pixels)).assumingMemoryBound(to: UInt64.self)
      for k in 0..<words { base[k] = random.next() }
      CVPixelBufferUnlockBaseAddress(pixels, [])
      #expect(adaptor.append(pixels, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: 10)))
    }
    input.markAsFinished()
    await writer.finishWriting()
    return try Data(contentsOf: url)
  }
}

/// The player fed by our own requests (15.3). What they carry and to whom is CoreHTTP's `MediaStreamTests`.
@Suite(.serialized, .timeLimit(.minutes(1)))
struct StreamedVideoTests {
  private func asset(_ streams: Movies, slice: Int64 = StreamedVideo.slice) throws -> PlayableVideo {
    try #require(StreamedVideo.make(streams, ["v"], slice: slice))
  }

  private func pictures(_ video: PlayableVideo) async throws -> Int {
    let reader = try AVAssetReader(asset: video.asset)
    let track = try #require(try await video.asset.loadTracks(withMediaType: .video).first)
    let output = AVAssetReaderTrackOutput(track: track, outputSettings: nil)
    reader.add(output)
    reader.startReading()
    var count = 0
    while let sample = output.copyNextSampleBuffer() { count += CMSampleBufferGetNumSamples(sample) }
    #expect(reader.status == .completed)
    return count
  }

  @Test func theWholeVideoArrivesThroughTheRequests() async throws {
    let movies = Movies(try await Movies.movie.value)
    let video = try asset(movies)
    #expect(try await video.asset.load(.duration).seconds == 3)
    #expect(try await pictures(video) == 30)
    #expect(movies.asked.first == .init(from: 0, count: 2))
    #expect(movies.asked.dropFirst().allSatisfy { ($0.count ?? .max) <= StreamedVideo.slice })
  }

  /// The editor's trim strip keeps the asset alone (34).
  @Test func theAssetAloneIsEnough() async throws {
    let movies = Movies(try await Movies.movie.value)
    let asset = try asset(movies).asset
    #expect(try await asset.load(.duration).seconds == 3)
    #expect(try await pictures(PlayableVideo(asset)) == 30)
  }

  @Test func itIsMadeOfManyParts() async throws {
    let movies = Movies(try await Movies.movie.value)
    #expect(movies.data.count > 1 << 18)
    #expect(try await pictures(try asset(movies, slice: 1 << 16)) == 30)
    #expect(movies.asked.count > 5)
  }

  @Test func aServerWithoutPartsWorksToo() async throws {
    let movies = Movies(try await Movies.movie.value, isRanged: false)
    #expect(try await pictures(try asset(movies)) == 30)
  }

  @Test func aConnectionThatBreaksOffGoesOnWhereItWas() async throws {
    // Which requests the player makes, and how long they are, is its own affair: every one after the probe breaks after its
    // first piece, three in all, so the test does not depend on it. Parts of 256 KB are four pieces.
    let broken = Mutex(0)
    let movies = Movies(try await Movies.movie.value) { number, part in
      guard number > 1 else { return part }
      var short = part
      let pieces = Mutex(0)
      short.next = {
        let isBreak = pieces.withLock { $0 += 1; return $0 == 2 } && broken.withLock { $0 += 1; return $0 <= 3 }
        if isBreak { throw URLError(.networkConnectionLost) }
        return try await part.next()
      }
      return short
    }
    #expect(movies.data.count > 1 << 18)
    #expect(try await pictures(try asset(movies, slice: 1 << 18)) == 30)
    #expect(broken.withLock { $0 } > 0)
  }

  @Test func whatDoesNotAnswerFailsAndIsNotAskedForEver() async throws {
    let movies = Movies(try await Movies.movie.value) { _, _ in throw AppError.unreachable }
    await #expect(throws: (any Error).self) { _ = try await asset(movies).asset.load(.duration) }
    #expect(movies.asked.count < 10)
    let silent = Movies(try await Movies.movie.value) { _, part in
      var none = part
      none.next = { nil }
      return none
    }
    await #expect(throws: (any Error).self) { _ = try await asset(silent).asset.load(.duration) }
    #expect(silent.asked.count < 10)
  }

  @Test func aPageIsNoVideo() async throws {
    let movies = Movies(Data("<html>Sign in</html>".utf8))
    await #expect(throws: (any Error).self) { _ = try await asset(movies).asset.load(.duration) }
  }

  @Test func onlyItsOwnAddressIsServedAndNothingIsInIt() async throws {
    let movies = Movies(try await Movies.movie.value)
    let url = try #require((try asset(movies).asset as? AVURLAsset)?.url)
    #expect(url.scheme == "gallery-video" && url.host() == "video" && url.query() == nil && !url.absoluteString.contains("v/"))
  }

  @Test func typesArePlayersTypes() {
    #expect(StreamedVideo.type("video/mp4") == "public.mpeg-4")
    #expect(StreamedVideo.type("video/quicktime; x=y") == "com.apple.quicktime-movie")
    #expect(StreamedVideo.type("application/octet-stream") == "public.mpeg-4")
    #expect(StreamedVideo.type(nil) == "public.mpeg-4" && StreamedVideo.type("text/html") == "public.mpeg-4")
  }
}
