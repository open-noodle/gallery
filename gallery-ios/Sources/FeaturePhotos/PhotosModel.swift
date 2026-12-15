import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// What the Photos tab shows.
public enum PhotosContent: Equatable, Sendable {
  /// Nothing is known yet.
  case loading
  case photos
  /// `received`: entries of the first sync so far.
  case empty(EmptyTimeline, received: Int = 0)
  case failed
}

/// What the Photos tab needs of the app.
public struct PhotosPorts: Sendable {
  public let timelines: any TimelinePort
  public let settings: AppSettingsPort
  /// Of the signed-in user.
  public let sync: LiveValue<SyncStatus>
  public let link: LiveValue<ServerLink?>
  public let device: any DeviceCatalog

  public init(
    _ timelines: any TimelinePort, settings: AppSettingsPort, sync: LiveValue<SyncStatus>, link: LiveValue<ServerLink?>,
    device: any DeviceCatalog
  ) {
    self.timelines = timelines
    self.settings = settings
    self.sync = sync
    self.link = link
    self.device = device
  }
}

/// The Photos tab's photos: which of them, and what is said when there are none. Reads only while `run` does.
@MainActor @Observable
public final class PhotosModel {
  public private(set) var content = PhotosContent.loading
  /// What is shown: the user's choice, where it means anything (`canChooseView`).
  public private(set) var view: LibraryView
  public private(set) var canChooseView = false
  public private(set) var settings: AppSettings
  public private(set) var access: PhotoAccess

  /// A list to show. `isOther`: it is not the same list with other photos.
  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public private(set) var index = TimelineIndex.empty

  @ObservationIgnored private let ports: PhotosPorts
  @ObservationIgnored private var source: (view: LibraryView, timeline: any TimelineSource)?
  @ObservationIgnored private var state = Shown.loading
  @ObservationIgnored private var status = SyncStatus()
  @ObservationIgnored private var isReachable: Bool
  /// The list the index on screen is of.
  @ObservationIgnored private var listShown: LibraryView?

  private enum Shown { case loading, ready, failed }

  public init(_ ports: PhotosPorts) {
    self.ports = ports
    settings = ports.settings.value
    access = ports.device.index.value.access
    status = ports.sync.value
    isReachable = ports.link.value?.isAvailable == true
    view = Self.view(ports.settings.value.libraryView, ports.timelines.hasTimelineSpace.value)
    canChooseView = ports.timelines.hasTimelineSpace.value == true
  }

  /// Not known yet counts as one, so that a remembered view does not load the timeline twice.
  static func view(_ chosen: LibraryView, _ hasSpace: Bool?) -> LibraryView { hasSpace == false ? .both : chosen }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { await self.followView() }
      group.addTask { for await settings in self.ports.settings.state.values() { await self.set(settings) } }
      group.addTask { for await status in self.ports.sync.values() { await self.set(status) } }
      group.addTask { for await link in self.ports.link.values() { await self.set(isReachable: link?.isAvailable == true) } }
      group.addTask { for await index in self.ports.device.index.values() { await self.set(index.access) } }
    }
  }

  // MARK: What the user does

  public func choose(_ view: LibraryView) { ports.settings.change { $0.libraryView = view } }

  public func showHeadings(_ on: Bool) { ports.settings.change { $0.dayHeadings = on } }

  public func showMemories(_ on: Bool) { ports.settings.change { $0.memoryLane = on } }

  /// Whether memories sit above the first day, as far as the user's choices go: only their own switch. The view narrows
  /// the photos, never the memories (`specs/2026-10-26-library-view-design.md`), as on Android.
  public var showsMemories: Bool { settings.memoryLane }

  public func keep(density: Int) { ports.settings.change { $0.density = density } }

  /// Reads what could not be read.
  public func retry() { source?.timeline.refresh() }

  public func requestAccess() async { access = await ports.device.requestAccess() }

  // MARK: What there is

  private func followView() async {
    var reading: (view: LibraryView, task: Task<Void, Never>)?
    let spaces = ports.timelines.hasTimelineSpace, settings = ports.settings.state
    let (changes, changed) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let watchers = [
      Task { for await _ in spaces.values() { changed.yield() } }, Task { for await _ in settings.values() { changed.yield() } },
    ]
    for await _ in changes {
      let has = spaces.value, now = Self.view(settings.value.libraryView, has)
      canChooseView = has == true
      if reading?.view == now { continue }
      reading?.task.cancel()
      await reading?.task.value
      let source = source(of: now)
      if view != now || listShown != now {
        view = now
        if listShown != nil, listShown != now { state = .loading }
        recount()
      }
      reading = (now, Task { await read(source, now) })
    }
    watchers.forEach { $0.cancel() }
    reading?.task.cancel()
    await reading?.task.value
  }

  private func source(of view: LibraryView) -> any TimelineSource {
    if let source, source.view == view { return source.timeline }
    let opened = ports.timelines.open(.main(view))
    source = (view, opened)
    return opened
  }

  private func read(_ source: any TimelineSource, _ view: LibraryView) async {
    for await now in source.states() {
      switch now {
      case .loading:
        state = .loading
        // Somebody else's photos, if it was another account's.
        if listShown != nil { show(.empty, of: view, isOther: true) }
      case .failed: state = .failed
      case let .ready(snapshot):
        if listShown == view, snapshot === index.snapshot {
          state = .ready
          break
        }
        let old = index, isOther = listShown != view || state == .loading && old.size == 0
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        state = .ready
        show(next, of: view, isOther: isOther)
      }
      recount()
    }
  }

  private func show(_ next: TimelineIndex, of view: LibraryView, isOther: Bool) {
    index = next
    listShown = view
    onIndex(next, isOther)
  }

  private func set(_ settings: AppSettings) { if self.settings != settings { self.settings = settings } }

  // Not its running count of lines while there are photos to look at.
  private func set(_ status: SyncStatus) {
    self.status = status
    recount()
  }

  private func set(isReachable: Bool) {
    self.isReachable = isReachable
    recount()
  }

  private func set(_ access: PhotoAccess) {
    if self.access != access { self.access = access }
    recount()
  }

  private func recount() {
    let now: PhotosContent = switch state {
    case .loading: index.size > 0 && listShown == view ? .photos : .loading
    case .failed: .failed
    case .ready:
      index.size > 0
        ? .photos
        : .empty(
          EmptyTimeline(.main(view), status, reachable: isReachable, access: access), received: status.isRunning ? status.received : 0
        )
    }
    if content != now { content = now }
  }
}
