import CoreAPI
import CoreModel
import GalleryStrings

extension PhotoActions {
  /// Remove from album on the shared selection bar: asked first, as the album's page asked; `remove` is the album's
  /// own. True when all of it went; what the server would not remove stays selected.
  @discardableResult
  public func removeFromAlbum(_ rows: [ViewerRow], _ remove: @MainActor ([ViewerRow]) async -> RemoveResult) async -> Bool {
    guard !rows.isEmpty else { return false }
    let question = ActionQuestion(
      title: S.remove_from_album, text: [S.remove_assets_album_confirmation], button: S.remove, isDestructive: true)
    let text = strings(S.remove_assets_album_confirmation, ["count": .number(rows.count)])
    guard await screen?.ask(question, [text]) == true else { return false }
    let result = await remove(rows)
    if result.error == nil, result.failed.isEmpty {
      toasts.say(strings(S.remove_from_album_action_prompt, ["count": .number(result.removed.count)]))
      return true
    }
    feel(.reject)
    toasts.say(strings(S.action_failed, ["count": .number(result.error == nil ? result.failed.count : rows.count)]))
    return false
  }

  /// Set as album cover on the shared selection bar; `set` is the album's own. True when it is the cover; refused, the photo stays
  /// selected.
  @discardableResult
  public func setAlbumCover(_ set: @MainActor () async -> AppError?) async -> Bool {
    let error = await set()
    feel(error == nil ? .confirm : .reject)
    toasts.say(strings(error == nil ? S.album_cover_updated : S.errors_unable_to_update_album_cover))
    return error == nil
  }
}
