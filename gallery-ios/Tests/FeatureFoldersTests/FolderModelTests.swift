import CoreAPI
import CoreModel
import CoreREST
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureFolders

/// A folder's page: what it shows in each state, what it asks the server, and Flutter's `folder_provider_test.dart`.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct FolderModelTests {
  final class Server: Sendable {
    struct State {
      var paths: Result<[String], AppError> = .success([])
      var photos: [String: [FolderPhoto]] = [:]
      var failing: AppError?
      var pathCalls = 0
      var photoCalls: [String] = []
      /// Answers of these folders wait until let go.
      var held: Set<String> = []
    }

    let state = Mutex(State())
    let online = Mutex(true)
    let onlineStream = AsyncStream.makeStream(of: Bool.self)
    let changeStream = AsyncStream.makeStream(of: Void.self)
    let gate = AsyncStream.makeStream(of: String.self)

    var ports: FolderPorts {
      FolderPorts(
        paths: { [self] in
          try state.withLock { s in
            s.pathCalls += 1
            return try s.paths.get()
          }
        },
        photos: { [self] query in
          // The answer is the one of the moment it was asked, however late it comes.
          let (held, answer) = state.withLock { s in
            s.photoCalls.append(query)
            let answer: Result<[FolderPhoto], AppError> = s.failing.map { .failure($0) } ?? .success(s.photos[query] ?? [])
            return (s.held.contains(query), answer)
          }
          if held { for await go in gate.stream where go == query { break } }
          return try answer.get()
        },
        isOnline: { [self] in online.withLock { $0 } },
        online: { [self] in onlineStream.stream },
        changes: { [self] in changeStream.stream }
      )
    }

    var pathCalls: Int { state.withLock { $0.pathCalls } }
    var photoCalls: [String] { state.withLock { $0.photoCalls } }
  }

  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }
  static func photo(_ n: UInt64, _ name: String, at: Int64) -> FolderPhoto { FolderPhoto(id: id(n), name: name, createdAt: at) }

  private func page(_ server: Server, _ path: String = "/") -> FolderPageModel {
    FolderPageModel(FolderBrowser(server.ports, strings: StringCatalog.shared.strings(.english)), path: path)
  }

  /// Polls the main actor until `done`, for what a running page does by itself.
  private func until(_ done: () -> Bool) async {
    for _ in 0..<2_000 where !done() { try? await Task.sleep(for: .milliseconds(5)) }
  }

  @Test func aFolderShowsItsFoldersThenItsPhotosInOrder() async {
    let server = Server()
    server.state.withLock {
      $0.paths = .success(["/mnt/b", "/mnt/a/x", "/mnt"])
      $0.photos["mnt"] = [Self.photo(1, "late", at: 30), Self.photo(2, "early", at: 10)]
    }
    let model = page(server, "/mnt")
    await model.reload()
    #expect(server.photoCalls == ["mnt"])
    guard case let .ready(folders, .ready(photos)) = model.content else { Issue.record("\(model.content)"); return }
    #expect(folders.map(\.name) == ["a", "b"] && folders.map(\.folders) == [1, 0])
    #expect(photos.map(\.name) == ["early", "late"])
    #expect(model.name == "mnt")

    model.flipOrder()
    guard case let .ready(down, .ready(later)) = model.content else { Issue.record("\(model.content)"); return }
    #expect(down.map(\.name) == ["b", "a"] && later.map(\.name) == ["late", "early"])
    // One order for every page of the account; the server is not asked again for it.
    #expect(FolderPageModel(model.browser, path: "/").browser.order == .descending)
    #expect(server.pathCalls == 1 && server.photoCalls.count == 1)
  }

  /// The page's search: its folders and photos by name, a near miss too; nothing called so is said, and it is no empty folder.
  @Test func aSearchFindsFoldersAndPhotosByName() async {
    let server = Server()
    server.state.withLock {
      $0.paths = .success(["/mnt/holiday", "/mnt/work"])
      $0.photos["mnt"] = [Self.photo(1, "holiday.jpg", at: 10), Self.photo(2, "scan.png", at: 20)]
    }
    let model = page(server, "/mnt")
    await model.reload()
    model.search = "holidy"
    guard case let .ready(folders, .ready(photos)) = model.content else { Issue.record("\(model.content)"); return }
    #expect(folders.map(\.name) == ["holiday"] && photos.map(\.name) == ["holiday.jpg"])
    model.search = "zebra"
    #expect(model.content == .noMatch)
    model.search = ""
    guard case let .ready(all, .ready(every)) = model.content else { Issue.record("\(model.content)"); return }
    #expect(all.count == 2 && every.count == 2 && server.photoCalls.count == 1)
  }

  @Test func theTopAsksForSlashAndHasNoName() async {
    let server = Server()
    server.state.withLock { $0.paths = .success(["/a"]) }
    let model = page(server)
    await model.reload()
    #expect(server.photoCalls == ["/"] && model.name == nil)
    #expect(model.content == .ready(folders: [FolderEntry(name: "a", path: "/a", folders: 0)], photos: .ready([])))
  }

  @Test func nothingInItIsEmptyAndAFolderNotInTheTreeIsNotFound() async {
    let server = Server()
    let top = page(server)
    await top.reload()
    #expect(top.content == .empty)
    server.state.withLock { $0.paths = .success(["/a"]) }
    let gone = page(server, "/b")
    await gone.reload()
    #expect(gone.content == .notFound)
  }

  @Test func aFailedTreeSaysSoAndRetries() async {
    let server = Server()
    server.state.withLock { $0.paths = .failure(.unreachable) }
    let model = page(server, "/a")
    await model.reload()
    #expect(model.content == .failed(isAway: true))
    server.state.withLock { $0.paths = .failure(.bug(CancellationError())) }
    await model.reload()
    #expect(model.content == .failed(isAway: false))
    server.state.withLock { $0.paths = .success(["/a"]) }
    model.retry()
    await until { model.content == .empty }
    #expect(model.content == .empty)
  }

  @Test func failedPhotosStillShowTheFolders() async {
    let server = Server()
    server.state.withLock {
      $0.paths = .success(["/a/b"])
      $0.failing = .offline
    }
    let model = page(server, "/a")
    await model.reload()
    #expect(model.content == .ready(folders: [FolderEntry(name: "b", path: "/a/b", folders: 0)], photos: .failed(isAway: true)))
  }

  /// Offline the page says so and asks nothing; what was shown is dropped, not kept as if it were current.
  @Test func offlineShowsNothingOldAndComesBack() async {
    let server = Server()
    server.online.withLock { $0 = false }
    server.state.withLock {
      $0.paths = .success(["/a"])
      $0.photos["/"] = [Self.photo(1, "p", at: 1)]
    }
    let model = page(server)
    let run = Task { await model.run() }
    defer { run.cancel() }
    try? await Task.sleep(for: .milliseconds(200))
    #expect(model.content == .offline && server.pathCalls == 0 && server.photoCalls.isEmpty)

    server.onlineStream.continuation.yield(true)
    await until { if case .ready(_, .ready) = model.content { true } else { false } }
    #expect(server.pathCalls == 1 && server.photoCalls == ["/"])

    server.onlineStream.continuation.yield(false)
    await until { model.content == .offline }
    #expect(model.content == .offline && model.browser.tree == .loading && model.photos == .loading)
    // The order cannot change while there is nothing to order.
    #expect(!model.browser.isOnline)
  }

  /// `folder_provider_test.dart`: remote content changes refetch the folder structure and the folder's photos.
  @Test func remoteChangesReadAgain() async {
    let server = Server()
    server.state.withLock { $0.paths = .success(["/a"]) }
    let model = page(server, "/a")
    let run = Task { await model.run() }
    defer { run.cancel() }
    await until { server.photoCalls.count == 1 && model.content == .empty }
    #expect(server.pathCalls == 1)

    server.state.withLock {
      $0.paths = .success(["/a/new"])
      $0.photos["a"] = [Self.photo(1, "p", at: 1)]
    }
    server.changeStream.continuation.yield()
    await until { server.photoCalls.count == 2 && model.content != .empty }
    #expect(server.pathCalls == 2 && server.photoCalls == ["a", "a"])
    #expect(model.content == .ready(
      folders: [FolderEntry(name: "new", path: "/a/new", folders: 0)], photos: .ready([Self.photo(1, "p", at: 1)])
    ))
  }

  /// An older answer that comes last never replaces a newer one.
  @Test func aLateAnswerIsDropped() async {
    let server = Server()
    server.state.withLock {
      $0.paths = .success(["/a"])
      $0.held = ["a"]
      $0.photos["a"] = [Self.photo(1, "old", at: 1)]
    }
    let model = page(server, "/a")
    let first = Task { await model.reload() }
    await until { server.photoCalls.count == 1 }
    server.state.withLock {
      $0.held = []
      $0.photos["a"] = [Self.photo(2, "new", at: 2)]
    }
    await model.reload()
    server.gate.continuation.yield("a")
    await first.value
    #expect(model.photos == .ready([Self.photo(2, "new", at: 2)]))
  }

  /// No selection: a tap opens the viewer over the photos as listed, nothing else.
  @Test func aTapOpensTheViewerOverTheListAsShown() async {
    let server = Server()
    server.state.withLock {
      $0.paths = .success(["/a"])
      $0.photos["a"] = [Self.photo(1, "b", at: 2), Self.photo(2, "a", at: 1), Self.photo(3, "c", at: 3)]
    }
    let model = page(server, "/a")
    var opened: [([RemoteId], RemoteId)] = []
    model.browser.hooks.open = { opened.append(($0, $1)) }
    await model.reload()
    model.flipOrder()
    model.open(Self.photo(1, "b", at: 2))
    #expect(opened.count == 1)
    #expect(opened.first?.0 == [Self.id(3), Self.id(1), Self.id(2)] && opened.first?.1 == Self.id(1))
  }

  @Test func aCrumbGoesBackExceptToItself() async {
    let server = Server()
    let model = page(server, "/a/b")
    var went: [String] = []
    model.browser.hooks.goTo = { went.append($0) }
    for crumb in model.crumbs { model.goTo(crumb) }
    #expect(went == ["/", "/a"])
  }
}
