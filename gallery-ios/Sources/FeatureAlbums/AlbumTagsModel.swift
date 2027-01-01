import CoreAPI
import CoreModel
import Observation

/// The user's tags on albums, for the album list and every album's page. As they were last known at once, then as the server
/// says them.
@MainActor @Observable
public final class AlbumTagsModel {
  /// Nil where nothing of them is shown: not known yet, turned off, or unknown to the server.
  public private(set) var now: AlbumTags?
  /// A change is on its way: the next waits for its answer.
  public private(set) var isBusy = false
  @ObservationIgnored var changed: () -> Void = {}
  @ObservationIgnored private let port: any AlbumTagsPort

  init(_ port: any AlbumTagsPort) { self.port = port }

  /// When a page that shows them opens. Without an answer what was known stands.
  public func read() async {
    if now == nil { set(await port.kept()) }
    do {
      let next = try await port.read()
      // A change that went out meanwhile knows better.
      if !isBusy { set(next) }
    } catch {}
  }

  public func on(_ album: RemoteId) -> [PhotoTag] { now?.on(album) ?? [] }

  /// Returns whether the server did it.
  public func change(_ album: RemoteId, add: [PhotoTag] = [], new: [String] = [], remove: [RemoteId] = []) async -> Bool {
    guard let now, !isBusy else { return false }
    isBusy = true
    defer { isBusy = false }
    guard let next = try? await port.change(now, album, add: add, new: new, remove: remove) else { return false }
    set(next)
    return true
  }

  private func set(_ next: AlbumTags?) {
    if now == next { return }
    now = next
    changed()
  }
}
