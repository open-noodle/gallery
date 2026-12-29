import CoreAPI
import CoreModel
import Foundation
import GalleryImages
import QuartzCore
import UITimeline

/// What the upload engine is doing with a photo (the upload engine fills it).
public typealias TileUploads = LiveValue<[RowKey: TileUpload]>

public enum TileUpload: Hashable, Sendable {
  case running(since: Double, seconds: Double)
  case finished(at: Double)
  case failed
}

/// A grid's pictures and marks, for as long as someone is signed in. Outlives the pages that show them.
@MainActor
public final class GridPictures: TimelineDetails {
  public let thumbs: Thumbs
  private let catalog: PhotoCatalog
  private var uploads: [RowKey: TileUpload] = [:]
  private var listeners: [(owner: () -> AnyObject?, changed: () -> Void)] = []
  private var isDue = false

  public init(_ catalog: PhotoCatalog, _ pictures: LibraryPictures) {
    self.catalog = catalog
    thumbs = Thumbs(pictures)
    pictures.listen { [weak thumbs] keys in
      if let keys { thumbs?.ready(keys) } else { DispatchQueue.main.async { MainActor.assumeIsolated { thumbs?.retry() } } }
    }
    catalog.listen(self) { [weak self] news in
      DispatchQueue.main.async { MainActor.assumeIsolated { self?.came(news) } }
    }
  }

  /// `changed` is called when what tiles show beyond the snapshot has come, or changed.
  public func listen(_ owner: AnyObject, _ changed: @escaping () -> Void) {
    listeners.removeAll { $0.owner() == nil || $0.owner() === owner }
    listeners.append(({ [weak owner] in owner }, changed))
  }

  /// Until it is cancelled.
  public func follow(_ source: TileUploads) async {
    for await now in source.values() {
      uploads = now
      tell()
    }
  }

  private func came(_ news: PhotoCatalog.News) {
    for key in news.changed { thumbs.invalidate(key) }
    guard !isDue else { return }
    isDue = true
    // A screen's facts come in several batches.
    DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(30)) { [weak self] in
      MainActor.assumeIsolated {
        self?.isDue = false
        self?.tell()
      }
    }
  }

  private func tell() { for one in listeners where one.owner() != nil { one.changed() } }

  /// Less than a second is one, never "0:00". Nil where nobody knows how long it is.
  private static func seconds(_ milliseconds: Int64?) -> Int? {
    guard let milliseconds, milliseconds > 0 else { return nil }
    return max(1, Int((milliseconds + 500) / 1000))
  }

  public func detail(_ key: RowKey) -> TileDetail? {
    guard let known = catalog.facts(key) else { return nil }
    var detail = TileDetail()
    if case let .facts(facts) = known {
      if facts.kind == .video { detail.seconds = Self.seconds(facts.milliseconds) }
      detail.stack = facts.stack
      detail.place = facts.city
      detail.wide = (facts.width ?? 0) > (facts.height ?? 0)
    }
    switch uploads[key] {
    case let .running(since, seconds): detail.upload = .running(since: since, seconds: seconds)
    case let .finished(at): detail.upload = .finished(at: at)
    case .failed: detail.upload = .failed
    case nil: break
    }
    return detail
  }
}
