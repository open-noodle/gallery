import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/space_album.model.dart';
import 'package:immich_mobile/domain/models/space_album_folder.model.dart';
import 'package:immich_mobile/gallery/super_administration/server_space_albums.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.providers.dart';
import 'package:immich_mobile/infrastructure/repositories/space_album.repository.dart';
import 'package:immich_mobile/providers/api.provider.dart';
import 'package:immich_mobile/providers/infrastructure/db.provider.dart';

final spaceAlbumRepositoryProvider = Provider<SpaceAlbumRepository>(
  (ref) => SpaceAlbumRepository(ref.watch(driftProvider)),
);

/// Watches all albums linked to the given [spaceId].
///
/// Emits a reactive [List<SpaceAlbum>] ordered by album name. Each
/// [SpaceAlbum] carries the joined metadata (name, thumbnailAssetId) and the
/// per-space link fields (showInTimeline).
///
/// A Space a super-administrator manages without being a member is never synced, so its albums come from the server
/// instead (one read; mutations invalidate it, see [spaceAlbumActionsProvider]).
final spaceAlbumsProvider = StreamProvider.family<List<SpaceAlbum>, String>(
  (ref, spaceId) => ref.watch(spaceReadFromServerProvider(spaceId))
      ? Stream.fromFuture(fetchServerSpaceAlbums(ref.watch(apiServiceProvider), spaceId))
      : ref.watch(spaceAlbumRepositoryProvider).watchLinkedAlbums(spaceId),
);

/// Watches all album folders of the given [spaceId].
///
/// Emits a reactive [List<SpaceAlbumFolder>], flat (not yet nested into a
/// tree — see `lib/utils/space_album_folders.dart` for that). Mirrors
/// [spaceAlbumsProvider]'s shape so [SpaceAlbumsPage] can watch both with the
/// same pattern.
final spaceAlbumFoldersProvider = StreamProvider.family<List<SpaceAlbumFolder>, String>(
  (ref, spaceId) => ref.watch(spaceReadFromServerProvider(spaceId))
      ? Stream.fromFuture(fetchServerSpaceAlbumFolders(ref.watch(apiServiceProvider), spaceId))
      : ref.watch(spaceAlbumRepositoryProvider).watchFolders(spaceId),
);
