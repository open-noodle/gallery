import CoreModel
import Foundation

/// A queue the Cleanup widget lists: its name, its count as the overview says it, its size and its first photo's picture.
public struct CleanupRow: Hashable, Sendable {
  public var queue: String
  public var name: WidgetSaying
  public var count: Int
  /// "6 files", "up to 14", "52 so far"; nil where the count is said as a number alone.
  public var countText: WidgetSaying?
  public var bytes: Int64
  public var picture: String?
  /// Cleanup on that queue.
  public var link: ShelfLink
}

public struct CleanupPlan: Hashable, Sendable {
  public var message: WidgetMessage?
  /// What could be freed.
  public var bytes: Int64 = 0
  /// Small: "you could free"; medium: "1.8 GiB to free"; nothing shown: "Nothing to free up".
  public var title: WidgetSaying?
  /// Small: "Review".
  public var action: WidgetSaying?
  /// "as of Sunday", for numbers more than a day old.
  public var stale: WidgetSaying?
  /// No queue has anything to review.
  public var isEmpty = false
  public var rows: [CleanupRow] = []
  public var link: ShelfLink?
  public var reload: WidgetTimelinePlan.Reload
  public var wish: WidgetSource?

  public init(message: WidgetMessage? = nil, reload: WidgetTimelinePlan.Reload, wish: WidgetSource? = nil) {
    self.message = message
    self.reload = reload
    self.wish = wish
  }
}

/// What the app found of the Cleanup overview: each queue that answered, with the id of its first photo where the widget shows
/// it, or a server without cleanup.
public struct ShelfCleanupFound: Hashable, Sendable {
  public struct Queue: Hashable, Sendable {
    public var id: String
    public var count: Int
    public var bytes: Int64
    public var analysing: Bool
    public var cover: RemoteId?

    public init(id: String, count: Int, bytes: Int64, analysing: Bool = false, cover: RemoteId? = nil) {
      self.id = id
      self.count = count
      self.bytes = bytes
      self.analysing = analysing
      self.cover = cover
    }
  }

  public var supported: Bool
  public var queues: [Queue]

  public init(supported: Bool = true, queues: [Queue]) {
    self.supported = supported
    self.queues = queues
  }

  public static let unsupported = ShelfCleanupFound(supported: false, queues: [])
}

/// The Cleanup overview's calls, for the widget (`OverviewModel.loadRest`): each quick win counted without filters, a queue the
/// user may not use left out, and the first photo of the queues the widget shows that have one (an empty queue has none).
public enum ShelfCleanupFetch {
  public static func fetch(
    kind: CleanupServerKind, count: @escaping @Sendable (CleanupQueue) async throws -> CleanupCount,
    cover: @escaping @Sendable (CleanupQueue) async throws -> CleanupAsset?
  ) async throws -> ShelfCleanupFound {
    switch kind {
    // One request to a Gallery server, none to any other (`CleanupSupport.probe`).
    case .stock: return .unsupported
    case .unknown: throw AppError.unreachable
    case .gallery: break
    }
    var answers: [CleanupQueue: Result<CleanupCount, any Error>] = [:]
    await withTaskGroup(of: (CleanupQueue, Result<CleanupCount, any Error>).self) { group in
      for queue in CleanupQueue.quickWins {
        group.addTask {
          do { return (queue, .success(try await count(queue))) } catch { return (queue, .failure(error)) }
        }
      }
      for await (queue, answer) in group { answers[queue] = answer }
    }
    var queues: [ShelfCleanupFound.Queue] = [], errors: [any Error] = []
    for queue in CleanupQueue.quickWins {
      switch answers[queue] {
      case let .success(found)?:
        queues.append(ShelfCleanupFound.Queue(
          id: queue.rawValue, count: found.count, bytes: wholeBytes(found.bytes), analysing: found.isAnalysing
        ))
      case let .failure(error)?:
        // Refused: this user may not use that queue, and the overview hides its card.
        if case AppError.forbidden = error { continue }
        errors.append(error)
      case nil: break
      }
    }
    if queues.isEmpty, !errors.isEmpty {
      // No such path: a server without cleanup. Anything else is not an answer, and what there was stays.
      if errors.allSatisfy(Self.isLastingNo) { return .unsupported }
      throw errors[0]
    }
    let shown = Set(WidgetPlanner.cleanupShown(queues.map { ($0.id, $0.count, $0.bytes) }).prefix(WidgetPlanner.cleanupRows))
    for at in queues.indices {
      guard let queue = CleanupQueue(rawValue: queues[at].id), shown.contains(queues[at].id), CleanupQueue.withCover.contains(queue)
      else { continue }
      queues[at].cover = (try? await cover(queue))?.flatMap { RemoteId($0.id) }
    }
    return ShelfCleanupFound(queues: queues)
  }

  private static func isLastingNo(_ error: any Error) -> Bool {
    switch error {
    case AppError.gone, AppError.unsupported: true
    default: false
    }
  }
}

extension WidgetPlanner {
  /// Queues the medium widget lists.
  public static let cleanupRows = 3
  /// Figures older than this show their age.
  public static let cleanupFresh: Int64 = 86_400_000

  /// The queues shown, the most bytes first, equal bytes in the overview's order; empty ones and those this build does not know
  /// are not.
  public static func cleanupShown(_ queues: [(id: String, count: Int, bytes: Int64)]) -> [String] {
    let order = CleanupQueue.quickWins.map(\.rawValue)
    return queues.filter { order.contains($0.id) && $0.count > 0 }
      .sorted { a, b in a.bytes != b.bytes ? a.bytes > b.bytes : order.firstIndex(of: a.id)! < order.firstIndex(of: b.id)! }
      .map(\.id)
  }

  /// What could be freed, and where (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"; the shared cases are
  /// `fixtures/widgets/cleanup.json`'s). The figures are the overview's when the app last fetched them; more than a day old, they
  /// say so.
  public static func cleanup(family: String, shelf contents: ShelfContents, now: Date) -> CleanupPlan {
    let shelf: Shelf
    switch contents {
    case .signedOut: return CleanupPlan(message: .signedOut, reload: .never)
    case .waiting: return CleanupPlan(message: .cleanupWaiting, reload: .never, wish: .cleanup)
    case let .ready(ready): shelf = ready
    }
    guard let cleanup = shelf.cleanup else { return CleanupPlan(message: .cleanupWaiting, reload: .never, wish: .cleanup) }
    let at = millis(now)
    if cleanup.supported == false {
      return CleanupPlan(message: .cleanupUnavailable, reload: .after(now.addingTimeInterval(retry)), wish: .cleanup)
    }
    var plan = CleanupPlan(reload: .never, wish: .cleanup)
    plan.link = .cleanup
    plan.bytes = cleanup.bytes
    if at - cleanup.fetchedAt > cleanupFresh {
      plan.stale = WidgetSaying("widget_cleanup_as_of", ["day": .day(cleanup.fetchedAt)])
      plan.reload = .after(now.addingTimeInterval(retry))
    } else {
      // When it turns stale.
      plan.reload = .after(Date(timeIntervalSince1970: Double(cleanup.fetchedAt + cleanupFresh + 1) / 1000))
    }
    let byId = Dictionary(cleanup.queues.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
    let shown = cleanupShown(cleanup.queues.map { ($0.id, $0.count, $0.bytes ?? 0) }).compactMap { byId[$0] }
    guard !shown.isEmpty else {
      plan.isEmpty = true
      plan.title = WidgetSaying("widget_cleanup_nothing")
      return plan
    }
    switch family {
    case "systemMedium":
      plan.title = WidgetSaying("widget_cleanup_to_free", ["size": .bytes(cleanup.bytes)])
      plan.rows = shown.prefix(cleanupRows).map { one in
        CleanupRow(
          queue: one.id, name: WidgetSaying("cleanup_queue_\(one.id)"), count: one.count, countText: countText(one),
          bytes: one.bytes ?? 0, picture: one.picture, link: .cleanup(one.id)
        )
      }
    default:
      plan.title = WidgetSaying("widget_cleanup_could_free")
      plan.action = WidgetSaying("widget_cleanup_review")
    }
    return plan
  }

  /// As the overview says a count (`CleanupWords.count`): files, up to, groups, so far; nil for the number alone.
  private static func countText(_ queue: ShelfCleanupQueue) -> WidgetSaying? {
    let count = ["count": WidgetSaying.Argument.number(queue.count)]
    switch CleanupQueue(rawValue: queue.id) {
    case .spaceHogs?: return WidgetSaying("cleanup_queue_count_files", count)
    case .bursts?: return WidgetSaying("cleanup_up_to_count", count)
    case .duplicates?: return WidgetSaying("cleanup_queue_count_groups", count)
    default: return queue.analysing == true ? WidgetSaying("cleanup_queue_count_so_far", count) : nil
    }
  }
}
