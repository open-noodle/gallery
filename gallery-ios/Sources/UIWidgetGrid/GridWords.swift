import GalleryStrings

/// What a page of widgets says in edit mode, and the identifiers its tests find it by: each page passes its own (the Filters
/// page passes the search keys it always had), so that the engine names no page.
public struct GridWords: Sendable {
  /// A string key to its text: a widget's or a size's name.
  public let name: @Sendable (String, Strings) -> String
  /// The widget menu's first item: "Edit Filters".
  public let editPage: StringKey
  public let size: StringKey
  public let hide: StringKey
  /// What − says on a widget that is removed rather than hidden (`GridWidget.Removal.remove`).
  public let remove: StringKey
  /// "Medium · 4×2" and "Medium, 4 by 2".
  public let sizeLabel: StringKey
  public let sizeValue: StringKey
  /// "People, position 3 of 11".
  public let position: StringKey
  public let moveEarlier: StringKey
  public let moveLater: StringKey
  public let moveToStart: StringKey
  public let moveToEnd: StringKey
  public let hidden: StringKey
  public let new: StringKey
  public let add: StringKey
  /// The Reset row, its question, its confirming button.
  public let resetAsk: StringKey
  public let resetMessage: StringKey
  public let resetConfirm: StringKey
  public let cancel: StringKey
  /// The page's own prefix of its identifiers: `filters` makes `filters-reset`.
  public let page: String

  public init(
    name: @escaping @Sendable (String, Strings) -> String, editPage: StringKey, size: StringKey, hide: StringKey, remove: StringKey,
    sizeLabel: StringKey, sizeValue: StringKey, position: StringKey, moveEarlier: StringKey, moveLater: StringKey,
    moveToStart: StringKey, moveToEnd: StringKey, hidden: StringKey, new: StringKey, add: StringKey, resetAsk: StringKey,
    resetMessage: StringKey, resetConfirm: StringKey, cancel: StringKey, page: String
  ) {
    self.name = name
    self.editPage = editPage
    self.size = size
    self.hide = hide
    self.remove = remove
    self.sizeLabel = sizeLabel
    self.sizeValue = sizeValue
    self.position = position
    self.moveEarlier = moveEarlier
    self.moveLater = moveLater
    self.moveToStart = moveToStart
    self.moveToEnd = moveToEnd
    self.hidden = hidden
    self.new = new
    self.add = add
    self.resetAsk = resetAsk
    self.resetMessage = resetMessage
    self.resetConfirm = resetConfirm
    self.cancel = cancel
    self.page = page
  }
}
