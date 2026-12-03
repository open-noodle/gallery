import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// Photos of the timeline, to be chosen from (17.4). What is there already is locked.
@MainActor @Observable
public final class PhotoPickerModel {
  public enum Content: Hashable, Sendable { case loading, photos, empty, failed }

  public private(set) var content = Content.loading
  public private(set) var locked: Set<RowKey> = []
  public private(set) var isDone = false
  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public var index: TimelineIndex { reader.index }

  @ObservationIgnored private let ports: AlbumsPorts
  @ObservationIgnored private let reader: TimelineReader
  @ObservationIgnored private let lock: () async -> Set<RowKey>

  /// `scope`: the photos to choose from, the whole timeline unless it is one album's (its cover).
  public init(_ ports: AlbumsPorts, scope: TimelineScope = .main(.both), locked: @escaping () async -> Set<RowKey>) {
    self.ports = ports
    lock = locked
    reader = TimelineReader(ports.timelines.open(scope))
  }

  /// Until it is cancelled. The photos wait for what is locked: a tap must not take in what is there already.
  public func run() async {
    locked = await lock()
    await reader.run { isOther in
      onIndex(reader.index, isOther)
      content = switch reader.state {
      case .loading: .loading
      case .failed: .failed
      case .ready: reader.index.size > 0 ? .photos : .empty
      }
    }
  }

  public func retry() { reader.retry() }

  /// In the order of the timeline.
  public func refs(_ chosen: Set<RowKey>) async -> [AssetRef] {
    let index = reader.index
    let rows = chosen.compactMap { key in index.find(key).map { (key, $0) } }.sorted { $0.1 < $1.1 }.map(\.0)
    return (try? await ports.albums.refs(rows.filter { !locked.contains($0) })) ?? []
  }
}
