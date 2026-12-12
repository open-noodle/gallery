import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/utils/background_sync.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.providers.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/infrastructure/space_album.provider.dart';
import 'package:immich_mobile/repositories/album_api_repository.dart';
import 'package:immich_mobile/repositories/shared_space_api.repository.dart';

/// Centralises the space-album mutation operations:
///   - [link]             — PUT  /shared-spaces/{id}/albums/{albumId} (one or more)
///   - [unlink]           — DELETE /shared-spaces/{id}/albums/{albumId}
///   - [toggleTimeline]   — PATCH  /shared-spaces/{id}/albums/{albumId}
///   - [addAssets]        — PUT  /albums/{albumId}/assets (server-only)
///   - [createFolder]     — POST   /shared-spaces/{id}/album-folders
///   - [renameFolder]     — PATCH  /shared-spaces/{id}/album-folders/{folderId}
///   - [moveFolder]       — PATCH  /shared-spaces/{id}/album-folders/{folderId}
///   - [deleteFolder]     — DELETE /shared-spaces/{id}/album-folders/{folderId}
///   - [moveAlbumToFolder] — PUT   /shared-spaces/{id}/albums/{albumId}/folder
///
/// Each operation calls the API repo, fires the sync-nudge
/// (`BackgroundSyncManager.syncRemote()`), then returns.
/// On API failure the exception propagates to the caller (the page is
/// responsible for showing the error toast and catching the exception).
///
/// The nudge is NOT fired when the API call throws — failure on the first
/// album in a batch aborts the whole operation (fail-fast). The caller shows
/// an error toast; the sync will catch up on the next regular cycle.
class SpaceAlbumActions {
  SpaceAlbumActions({
    required this._repo,
    required this._albumApiRepo,
    required this._syncManager,
    this._onSpaceChanged,
  });

  final SharedSpaceApiRepository _repo;
  final AlbumApiRepository _albumApiRepo;
  final BackgroundSyncManager _syncManager;

  /// Called after each change to [spaceId]'s albums or folders, once the sync nudge has run. A Space read from the
  /// server (a super-administrator's non-member Space) has no sync to refresh it, so the provider re-reads it here.
  final void Function(String spaceId)? _onSpaceChanged;

  Future<void> _changed(String spaceId) async {
    await _syncManager.syncRemote();
    _onSpaceChanged?.call(spaceId);
  }

  /// Link one or more albums to a space.
  ///
  /// Calls PUT for each albumId sequentially. On success fires one sync-nudge.
  /// If [albumIds] is empty, does nothing (no API call, no nudge).
  ///
  /// [folderId] is the space album folder to link into; null means the space root. Callers
  /// linking from inside a folder must pass it, or the album lands at the root instead of
  /// where the user is looking.
  Future<void> link(String spaceId, List<String> albumIds, {String? folderId}) async {
    if (albumIds.isEmpty) {
      return;
    }
    for (final albumId in albumIds) {
      await _repo.linkAlbum(spaceId, albumId, folderId: folderId);
    }
    await _changed(spaceId);
  }

  /// Unlink a single album from a space.
  Future<void> unlink(String spaceId, String albumId) async {
    await _repo.unlinkAlbum(spaceId, albumId);
    await _changed(spaceId);
  }

  /// Toggle the `showInTimeline` flag for a space-album link.
  ///
  /// Pass [current] as the album's current `showInTimeline` value; the method
  /// sends the inverse.
  Future<void> toggleTimeline(String spaceId, String albumId, {required bool current}) async {
    await _repo.updateAlbumLink(spaceId, albumId, showInTimeline: !current);
    await _changed(spaceId);
  }

  /// Add assets to a linked album via the **server-only** REST path.
  ///
  /// A linked album may be "absorbed" — present only in `shared_space_album`
  /// with no local `remote_album` row — so the personal-album add path (which
  /// also writes the local `remote_album_asset` junction) would hit a foreign
  /// key violation. This routes through [AlbumApiRepository.addAssets]
  /// (the REST add only) and then nudges sync; the server is the source of
  /// truth and `spaceAlbum()`'s Drift watch surfaces the new assets.
  ///
  /// Returns the number of assets the server actually added. If [assetIds] is
  /// empty, does nothing (no API call, no nudge). On API failure the exception
  /// propagates and the nudge is skipped (fail-fast).
  Future<int> addAssets(String albumId, List<String> assetIds) async {
    if (assetIds.isEmpty) {
      return 0;
    }
    final result = await _albumApiRepo.addAssets(albumId, assetIds);
    await _syncManager.syncRemote();
    return result.added.length;
  }

  /// Create a folder in [spaceId], optionally nested under [parentId].
  Future<void> createFolder(String spaceId, String name, {String? parentId}) async {
    await _repo.createAlbumFolder(spaceId, name, parentId: parentId);
    await _changed(spaceId);
  }

  /// Rename a folder.
  Future<void> renameFolder(String spaceId, String folderId, String name) async {
    await _repo.renameAlbumFolder(spaceId, folderId, name);
    await _changed(spaceId);
  }

  /// Move a folder under [parentId], or to the space root when [parentId] is null.
  Future<void> moveFolder(String spaceId, String folderId, String? parentId) async {
    await _repo.moveAlbumFolder(spaceId, folderId, parentId);
    await _changed(spaceId);
  }

  /// Delete a folder. Direct children are promoted one level up server-side.
  Future<void> deleteFolder(String spaceId, String folderId) async {
    await _repo.deleteAlbumFolder(spaceId, folderId);
    await _changed(spaceId);
  }

  /// Move a linked album into [folderId], or to the space root when [folderId] is null.
  Future<void> moveAlbumToFolder(String spaceId, String albumId, String? folderId) async {
    await _repo.setAlbumFolder(spaceId, albumId, folderId);
    await _changed(spaceId);
  }
}

/// Provider for [SpaceAlbumActions].
///
/// Override [sharedSpaceApiRepositoryProvider] and [backgroundSyncProvider] in
/// tests to inject mocks.
final spaceAlbumActionsProvider = Provider<SpaceAlbumActions>((ref) {
  return SpaceAlbumActions(
    repo: ref.watch(sharedSpaceApiRepositoryProvider),
    albumApiRepo: ref.watch(albumApiRepositoryProvider),
    syncManager: ref.watch(backgroundSyncProvider),
    onSpaceChanged: (spaceId) {
      if (ref.read(spaceReadFromServerProvider(spaceId))) {
        ref.invalidate(spaceAlbumsProvider(spaceId));
        ref.invalidate(spaceAlbumFoldersProvider(spaceId));
      }
    },
  );
});
