import 'package:flutter/material.dart';
import 'package:immich_mobile/generated/translations.g.dart';

/// Space-role-gated kebab menu for the Space Album detail page.
///
/// When [canEdit] is false, renders [SizedBox.shrink] (no menu).
/// When [canEdit] is true, renders a [PopupMenuButton] with these items:
///   - Add photos   (Key: space-album-kebab-add)
///   - Create link to share  (Key: space-album-kebab-share-link), only when
///     [onCreateSharedLink] is given
///   - Show in timeline / Hide from timeline  (Key: space-album-kebab-toggle)
///   - Unlink from space  (Key: space-album-kebab-unlink)
///
/// The [onAddPhotos], [onToggleTimeline], [onUnlink] callbacks are supplied by
/// the caller — [SpaceAlbumDetailPage] wires all three to real mutations through
/// [SpaceAlbumActions]. This widget only decides whether the menu is shown and
/// which items it contains.
class SpaceAlbumKebab extends StatelessWidget {
  const SpaceAlbumKebab({
    super.key,
    required this.canEdit,
    required this.showInTimeline,
    required this.onAddPhotos,
    required this.onToggleTimeline,
    required this.onUnlink,
    this.onCreateSharedLink,
    this.toggleEnabled = true,
  });

  final bool canEdit;
  final bool showInTimeline;
  final VoidCallback onAddPhotos;
  final VoidCallback onToggleTimeline;
  final VoidCallback onUnlink;

  /// Opens the space-scoped album link flow (#1018). The server allows it to space Owners and
  /// Editors, the same roles as [canEdit], so web and mobile offer it to the same people (#1387).
  final VoidCallback? onCreateSharedLink;

  /// Whether the "Show/Hide in timeline" menu item is interactive.
  ///
  /// Set to [false] while the album stream is unresolved so an editor who
  /// taps the item before metadata loads neither no-ops silently nor triggers
  /// a premature mutation.
  final bool toggleEnabled;

  @override
  Widget build(BuildContext context) {
    if (!canEdit) {
      return const SizedBox.shrink();
    }

    return PopupMenuButton<_KebabAction>(
      onSelected: (action) {
        switch (action) {
          case _KebabAction.add:
            onAddPhotos();
          case _KebabAction.shareLink:
            onCreateSharedLink?.call();
          case _KebabAction.toggle:
            onToggleTimeline();
          case _KebabAction.unlink:
            onUnlink();
        }
      },
      itemBuilder: (context) => [
        PopupMenuItem<_KebabAction>(
          key: const Key('space-album-kebab-add'),
          value: _KebabAction.add,
          child: Text(context.t.add_photos),
        ),
        if (onCreateSharedLink != null)
          PopupMenuItem<_KebabAction>(
            key: const Key('space-album-kebab-share-link'),
            value: _KebabAction.shareLink,
            child: Text(context.t.create_link_to_share),
          ),
        PopupMenuItem<_KebabAction>(
          key: const Key('space-album-kebab-toggle'),
          value: _KebabAction.toggle,
          enabled: toggleEnabled,
          child: Text(
            showInTimeline
                ? context.t.space_albums_hide_from_space_photos
                : context.t.spaces_linked_albums_show_in_timeline,
          ),
        ),
        PopupMenuItem<_KebabAction>(
          key: const Key('space-album-kebab-unlink'),
          value: _KebabAction.unlink,
          child: Text(context.t.space_album_unlink_from_space),
        ),
      ],
    );
  }
}

enum _KebabAction { add, shareLink, toggle, unlink }
