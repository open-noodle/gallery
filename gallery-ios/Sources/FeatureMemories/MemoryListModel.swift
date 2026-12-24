import CoreAPI
import CoreModel
import Foundation
import Observation

/// Every memory there is, or the saved ones (`memory_list.page.dart`). The choice is the visit's.
@MainActor @Observable
public final class MemoryListModel {
  public enum Content: Equatable, Sendable {
    case loading
    case memories
    case empty
    /// The server could not be asked, and nothing was synced.
    case failed
  }

  public private(set) var isSaved = false
  public private(set) var memories: [Memory] = []
  public private(set) var content = Content.loading
  /// They are the viewer's own, as they were synced: the server could not be asked.
  public private(set) var isLocal = false
  public private(set) var isLoadingMore = false
  /// The next page could not be read.
  public private(set) var moreFailed = false
  @ObservationIgnored private let source: any Memories
  private var next: MemoryCursor?
  @ObservationIgnored private var visit = 0

  public init(_ source: any Memories) { self.source = source }

  public var hasMore: Bool { next != nil }

  public func showSaved(_ on: Bool) async {
    guard isSaved != on else { return }
    isSaved = on
    memories = []
    content = .loading
    await load()
  }

  /// What is shown stays until there is something else.
  public func load() async {
    visit += 1
    let now = visit, saved = isSaved
    var page: MemoryPage?
    do { page = try await source.page(saved: saved, after: nil) } catch {}
    if Task.isCancelled && page == nil { return }
    let found: [Memory]
    // Any failure, as in the Flutter app: what was synced is better than an error.
    if let page { found = page.memories } else { found = await source.synced(saved: saved) }
    guard now == visit else { return }
    memories = found
    isLocal = page == nil && !found.isEmpty
    next = page?.next
    moreFailed = false
    isLoadingMore = false
    content = !found.isEmpty ? .memories : page == nil ? .failed : .empty
    // The server may leave a whole page out.
    if page != nil, found.isEmpty, next != nil { await more() }
  }

  /// Every page that is left, for a search. It stops where one cannot be read, and when it is cancelled.
  public func all() async {
    while hasMore, !moreFailed, !Task.isCancelled {
      let before = next
      await more()
      // Another read is under way, or the server gave the same page again.
      if next == before {
        guard isLoadingMore else { return }
        try? await Task.sleep(for: .milliseconds(50))
      }
    }
  }

  /// The end of the list comes into sight.
  public func more() async {
    guard let cursor = next, !isLoadingMore else { return }
    isLoadingMore = true
    moreFailed = false
    let now = visit
    do {
      let page = try await source.page(saved: isSaved, after: cursor)
      guard now == visit else { return }
      let known = Set(memories.map(\.id))
      memories += page.memories.filter { !known.contains($0.id) }
      next = page.next
      if !memories.isEmpty { content = .memories }
    } catch {
      guard now == visit else { return }
      moreFailed = true
    }
    isLoadingMore = false
  }
}
