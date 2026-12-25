import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Observation
import UIMotion

/// What the recaps need of the app.
@MainActor
public struct RecapPorts {
  /// The shorter side in pixels. Throws what `ImageLoader.load` does.
  public typealias Face = @Sendable (RemoteId, _ side: Int) async throws -> CGImage

  public let recaps: any Recaps
  public let face: Face

  public init(_ recaps: any Recaps, face: @escaping Face) {
    self.recaps = recaps
    self.face = face
  }

  public init(_ recaps: any Recaps, _ loader: ImageLoader) {
    self.init(recaps) { try await loader.load(ImageRequest(.face($0), .cell, side: $1)).image }
  }
}

/// The recaps there are, above the memories. What was read stays when it cannot be read again.
@MainActor @Observable
public final class RecapShelfModel {
  public private(set) var list = RecapList(years: [], allTimeCount: 0)
  @ObservationIgnored private let recaps: any Recaps

  public init(_ recaps: any Recaps) { self.recaps = recaps }

  /// Nothing says that it failed: the memories below are what the page is for.
  public func load() async {
    if let found = try? await recaps.list(), found != list { list = found }
  }
}

/// One recap on its way to the screen.
@MainActor @Observable
public final class RecapModel {
  public enum Content: Equatable, Sendable {
    case loading
    case recap(Recap)
    case failed
  }

  public let year: Int?
  public private(set) var content = Content.loading
  @ObservationIgnored private let recaps: any Recaps

  public init(_ recaps: any Recaps, year: Int?) {
    self.recaps = recaps
    self.year = year
  }

  public func load() async {
    content = .loading
    do {
      let recap = try await recaps.recap(year)
      content = recap.pages.isEmpty ? .failed : .recap(recap)
    } catch {
      if !Task.isCancelled { content = .failed }
    }
  }
}

/// Runs the clock: which page is seen and how far along it is. The last one stays.
@MainActor @Observable
public final class RecapPlay {
  public let count: Int
  public private(set) var page = 0
  public private(set) var progress = 0.0
  public var isPaused = false
  /// A finger is down.
  public var isHeld = false
  /// Whoever hears the pages goes on by themselves.
  public var isHeard = false
  /// Another app is in front, or a sheet.
  public var isCovered = false
  /// The music is being chosen: the pages wait, and it is heard.
  public var isChoosing = false
  /// How long a page that begins now stays, in seconds. Music makes it end on a beat.
  @ObservationIgnored public var stay: () -> Double = { Approved.Memory.photo }
  @ObservationIgnored private var length = Approved.Memory.photo

  public init(count: Int) { self.count = count }

  public var isLast: Bool { page >= count - 1 }
  public var isRunning: Bool { !isPaused && !isHeld && !isHeard && !isCovered && !isChoosing && !isLast }
  /// The music waits too. On the last page it goes on.
  public var isSilent: Bool { isCovered || !isChoosing && (isPaused || isHeld) }

  public func tick(_ seconds: Double) {
    guard isRunning else { return }
    // A stall does not take a page with it.
    progress += min(max(seconds, 0), 0.1) / length
    if progress >= 1 { go(1) }
  }

  public func go(_ step: Int) {
    let to = min(max(page + step, 0), max(0, count - 1))
    if to == page, step > 0 { return }
    page = to
    progress = 0
    length = max(stay(), 1)
  }

  /// How full the mark of a page is.
  public func fill(_ at: Int) -> Double { at < page || at == page && isLast ? 1 : at == page ? progress : 0 }
}
