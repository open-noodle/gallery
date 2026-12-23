#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIWidgetGrid

// The Filters page's edit mode is the widget grid's (`UIWidgetGrid`, moved there for #1425): what a finger does to a
// widget or a handle, the jiggle, the badges, Hidden and Reset. Here: the words it says on this page, which are the search
// keys it always said.

extension GridWords {
  /// The Filters page's.
  static let filters = GridWords(
    name: { SearchWords.key($0, $1) }, editPage: S.search_edit_filters, size: S.size, hide: S.search_edit_hide, remove: S.remove,
    sizeLabel: S.search_edit_size_label, sizeValue: S.search_edit_size_value, position: S.search_edit_position,
    moveEarlier: S.library_move_earlier, moveLater: S.library_move_later, moveToStart: S.search_edit_move_to_start,
    moveToEnd: S.search_edit_move_to_end, hidden: S.search_edit_hidden, new: S.search_edit_new, add: S.add,
    resetAsk: S.search_edit_reset_layout_ask, resetMessage: S.search_edit_reset_message, resetConfirm: S.search_edit_reset_layout,
    cancel: S.cancel, page: "filters")
}

extension GridEditor where Layout == SearchLayout {
  /// What VoiceOver says after a move: "People, position 3 of 11".
  static func announce(_ position: SearchLayout.Position?, _ widget: SearchWidget, _ tr: Strings) {
    announce(position, name: widget.name, .filters, tr)
  }
}
#endif
