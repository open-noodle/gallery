import CoreAPI
import CoreGraphics
import CoreModel
import CoreREST
import Foundation
import GalleryStrings
import Observation

/// What the folder view needs of the app.
public struct FolderPorts: Sendable {
  public var paths: @Sendable () async throws -> [String]
  /// A folder's photos, by `FolderTree.query`.
  public var photos: @Sendable (_ query: String) async throws -> [FolderPhoto]
  /// A photo's thumbnail, `side` pixels on its longer side.
  public var picture: @Sendable (_ id: RemoteId, _ side: Int) async -> CGImage?
  public var isOnline: @Sendable () -> Bool
  /// Whether the server answers, now and on every change.
  public var online: @Sendable () -> AsyncStream<Bool>
  /// The server's photos changed: Flutter's `remoteContentChangedCount`.
  public var changes: @Sendable () -> AsyncStream<Void>

  public init(
    paths: @escaping @Sendable () async throws -> [String], photos: @escaping @Sendable (String) async throws -> [FolderPhoto],
    picture: @escaping @Sendable (RemoteId, Int) async -> CGImage? = { _, _ in nil },
    isOnline: @escaping @Sendable () -> Bool = { true },
    online: @escaping @Sendable () -> AsyncStream<Bool> = { AsyncStream { $0.finish() } },
    changes: @escaping @Sendable () -> AsyncStream<Void> = { AsyncStream { $0.finish() } }
  ) {
    self.paths = paths
    self.photos = photos
    self.picture = picture
    self.isOnline = isOnline
    self.online = online
    self.changes = changes
  }
}

/// What only the app can do: the viewer over a folder's photos, and its navigation.
@MainActor public struct FolderHooks {
  /// The photos in the order shown, and the one tapped.
  public var open: (_ photos: [RemoteId], _ at: RemoteId) -> Void = { _, _ in }
  /// Back to a folder that is under this one on the stack, from its breadcrumb.
  public var goTo: (_ path: String) -> Void = { _ in }
  public init() {}
}

/// The folder view of one account: the tree, read once for all its pages, and their order. Nothing of it is kept while
/// the server cannot be reached, so nothing old is shown then.
@MainActor @Observable
public final class FolderBrowser {
  public enum Tree: Equatable {
    case loading
    case ready(FolderTree)
    /// `isAway`: because the server could not be reached.
    case failed(isAway: Bool)
  }

  public private(set) var tree = Tree.loading
  public private(set) var isOnline: Bool
  /// Shared by every page, for as long as the account is signed in.
  public var order = FolderOrder.ascending
  @ObservationIgnored public var hooks = FolderHooks()
  @ObservationIgnored let ports: FolderPorts
  public let strings: Strings
  @ObservationIgnored private var running: Task<Void, Never>?
  @ObservationIgnored private var again = false
  @ObservationIgnored private var pictures: [RemoteId: CGImage] = [:]
  @ObservationIgnored private var pictureOrder: [RemoteId] = []

  public init(_ ports: FolderPorts, strings: Strings) {
    self.ports = ports
    self.strings = strings
    isOnline = ports.isOnline()
  }

  /// Reads the tree. A read asked for while one runs is made once more after it, so the last change is never missed.
  func loadTree() async {
    if let running {
      again = true
      return await running.value
    }
    repeat {
      again = false
      let task = Task { await fetchTree() }
      running = task
      await task.value
      running = nil
    } while again && isOnline
  }

  private func fetchTree() async {
    guard isOnline else { return }
    do {
      let paths = try await ports.paths()
      guard isOnline else { return }
      tree = .ready(FolderTree(paths: paths))
    } catch {
      guard isOnline else { return }
      tree = .failed(isAway: isAway(error))
    }
  }

  func went(online: Bool) {
    guard online != isOnline else { return }
    isOnline = online
    if !online {
      tree = .loading
      pictures = [:]
      pictureOrder = []
    }
  }

  /// Kept in memory only, and only while the server answers.
  func picture(_ id: RemoteId, side: Int) async -> CGImage? {
    if let kept = pictures[id] { return kept }
    guard isOnline, let image = await ports.picture(id, side), isOnline else { return nil }
    if pictures.updateValue(image, forKey: id) == nil { pictureOrder.append(id) }
    if pictureOrder.count > 400 {
      for old in pictureOrder.prefix(100) { pictures[old] = nil }
      pictureOrder.removeFirst(100)
    }
    return image
  }
}

/// One folder's page: its folders from the tree, its photos from the server.
@MainActor @Observable
public final class FolderPageModel {
  public enum Photos: Equatable {
    case loading
    case ready([FolderPhoto])
    case failed(isAway: Bool)
  }

  public enum Content: Equatable {
    case offline
    case loading
    case failed(isAway: Bool)
    case notFound
    case empty
    /// Nothing of this folder is called what is typed.
    case noMatch
    case ready(folders: [FolderEntry], photos: Photos)
  }

  public let path: String
  public let browser: FolderBrowser
  public private(set) var photos = Photos.loading
  /// What is typed in the page's search: the folders and photos of this folder, by name.
  public var search = ""
  @ObservationIgnored private var generation = 0

  public init(_ browser: FolderBrowser, path: String) {
    self.browser = browser
    self.path = path
  }

  /// The top has the page's own name.
  public var name: String? { FolderTree.names(path).last }

  public var crumbs: [FolderCrumb] { FolderTree.crumbs(path) }

  public var content: Content {
    guard browser.isOnline else { return .offline }
    switch browser.tree {
    case .loading: return .loading
    case let .failed(isAway): return .failed(isAway: isAway)
    case let .ready(tree):
      guard tree.has(path) else { return .notFound }
      let folders = tree.folders(in: path, browser.order)
      let shown: Photos = if case let .ready(list) = photos { .ready(sortedPhotos(list, browser.order)) } else { photos }
      if folders.isEmpty {
        switch shown {
        case .loading: return .loading
        case let .ready(list) where list.isEmpty: return .empty
        default: break
        }
      }
      let kept = ListMatch.kept(folders, search) { [$0.name] }
      guard case let .ready(list) = shown else { return .ready(folders: kept, photos: shown) }
      let named = ListMatch.kept(list, search) { [$0.name] }
      return kept.isEmpty && named.isEmpty ? .noMatch : .ready(folders: kept, photos: .ready(named))
    }
  }

  /// Until the page goes: reads, then reads again when the server's photos change or it answers again.
  public func run() async {
    await reload()
    await withTaskGroup(of: Void.self) { group in
      let ports = browser.ports
      group.addTask { [weak self] in
        for await up in ports.online() {
          await self?.went(online: up)
        }
      }
      group.addTask { [weak self] in
        for await _ in ports.changes() {
          await self?.reload()
        }
      }
    }
  }

  private func went(online: Bool) async {
    let was = browser.isOnline
    browser.went(online: online)
    if !online {
      generation += 1
      photos = .loading
    } else if !was {
      await reload()
    }
  }

  public func retry() { Task { await reload() } }

  /// The tree and this folder's photos. What was shown stays until the new answer, so a change does not blink.
  public func reload() async {
    guard browser.isOnline else { return }
    generation += 1
    let mine = generation, query = FolderTree.query(path), ports = browser.ports
    async let tree: Void = browser.loadTree()
    let read: Photos
    do {
      read = .ready(try await ports.photos(query))
    } catch {
      read = .failed(isAway: isAway(error))
    }
    await tree
    // A newer read, or the server went away meanwhile.
    guard mine == generation, browser.isOnline else { return }
    photos = read
  }

  public func flipOrder() { browser.order = browser.order.flipped }

  /// No selection here: a tap only opens, over the photos as they are listed.
  public func open(_ photo: FolderPhoto) {
    guard case let .ready(_, photos) = content, case let .ready(list) = photos else { return }
    browser.hooks.open(list.map(\.id), photo.id)
  }

  public func goTo(_ crumb: FolderCrumb) {
    guard crumb.path != path else { return }
    browser.hooks.goTo(crumb.path)
  }
}

func isAway(_ error: any Error) -> Bool {
  switch error as? AppError {
  case .offline?, .unreachable?, .localNetworkNotAllowed?, .unverifiedNetwork?: true
  default: false
  }
}
