import CoreAPI
import CoreModel
import Observation

/// What the Tags page asks of the rest. The app makes one per account.
@MainActor public struct TagsServices {
  public let calls: any TagsPort
  /// Whether the user has tags turned on, now and on every change.
  public var isOn: () -> AsyncStream<Bool>
  /// The photos on this phone among these, by their rows, for covers.
  public var rows: ([RemoteId]) async -> [RemoteId: RowKey]

  public init(
    calls: any TagsPort, isOn: @escaping () -> AsyncStream<Bool>, rows: @escaping ([RemoteId]) async -> [RemoteId: RowKey]
  ) {
    self.calls = calls
    self.isOn = isOn
    self.rows = rows
  }
}

/// The viewer's tags, for Collections and the Tags page: the last list at once, then what the server says now.
@MainActor @Observable public final class TagsModel {
  public enum State: Equatable, Sendable { case loading, ready, failed }

  public private(set) var state = State.loading
  public private(set) var list = TagList([])
  private var covers: [RemoteId: RowKey] = [:]
  @ObservationIgnored private let services: TagsServices
  @ObservationIgnored private var reading: Task<Void, Never>?

  public init(_ services: TagsServices) { self.services = services }

  /// Collections has its shelf: known, on, and there are some.
  public var hasSome: Bool { !list.isEmpty }

  /// While somebody looks: read now, and again when tags are turned on.
  public func run() async {
    for await isOn in services.isOn() {
      guard isOn else {
        list = TagList([])
        state = .ready
        continue
      }
      await refresh()
    }
  }

  /// One reading at a time: Collections and the page may both look.
  public func refresh() async {
    if let reading { return await reading.value }
    let task = Task { await read() }
    reading = task
    await task.value
    reading = nil
  }

  private func read() async {
    if list.isEmpty, let kept = await services.calls.kept(), !kept.isEmpty { await show(kept) }
    do {
      await show(try await services.calls.read())
    } catch {
      if list.isEmpty { state = .failed }
    }
  }

  private func show(_ now: TagList) async {
    if now != list || state != .ready {
      let ids = now.all.compactMap(\.cover)
      covers = await services.rows(ids)
      list = now
    }
    state = .ready
  }

  public func cover(_ tag: TagEntry) -> RowKey? { tag.cover.flatMap { covers[$0] } }

  /// The ids a tag's photos are asked by: those of everybody who has the path, where they are known, or what the page came with.
  public func ids(_ path: String, or known: [RemoteId]) -> [RemoteId] { list[path]?.ids ?? known }

  /// Where a tag leads: to the tags under it, or to its photos.
  public func route(_ tag: TagEntry) -> Route {
    list.level(tag.value).isEmpty ? .tag(tag.value, ids: tag.ids) : .tags(path: tag.value)
  }
}
