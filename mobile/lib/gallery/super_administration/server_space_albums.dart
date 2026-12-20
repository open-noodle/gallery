import 'package:immich_mobile/domain/models/space_album.model.dart';
import 'package:immich_mobile/domain/models/space_album_folder.model.dart';
import 'package:immich_mobile/services/api.service.dart';
import 'package:openapi/api.dart';

/// A Space's linked albums and album folders read from the server, for a Space the super-administrator is not a
/// member of (the phone syncs neither for it). Same shapes as the local `SpaceAlbumRepository` watches, ordered the
/// same way (albums by name), so the shelf, the albums page and the album page cannot tell the two apart.

DateTime? _utcDay(DateTime? value) {
  if (value == null) {
    return null;
  }
  final utc = value.toUtc();
  return DateTime.utc(utc.year, utc.month, utc.day);
}

SpaceAlbum spaceAlbumFromDto(SharedSpaceLinkedAlbumDto dto) => SpaceAlbum(
  id: dto.id,
  name: dto.albumName,
  description: (dto.description?.isEmpty ?? true) ? null : dto.description,
  thumbnailAssetId: dto.albumThumbnailAssetId,
  showInTimeline: dto.showInTimeline,
  folderId: dto.folderId,
  assetCount: dto.assetCount,
  linkedAt: dto.linkedAt,
  updatedAt: dto.updatedAt,
  createdAt: dto.createdAt,
  startDate: _utcDay(dto.startDate.orElse(null)),
  endDate: _utcDay(dto.endDate.orElse(null)),
);

Future<List<SpaceAlbum>> fetchServerSpaceAlbums(ApiService api, String spaceId) async {
  final dtos = await api.sharedSpacesApi.getSharedSpaceAlbums(spaceId) ?? const <SharedSpaceLinkedAlbumDto>[];
  return [for (final dto in dtos) spaceAlbumFromDto(dto)]..sort((a, b) => a.name.compareTo(b.name));
}

Future<List<SpaceAlbumFolder>> fetchServerSpaceAlbumFolders(ApiService api, String spaceId) async {
  final dtos = await api.sharedSpacesApi.getSharedSpaceAlbumFolders(spaceId) ?? const <SharedSpaceAlbumFolderDto>[];
  return [
    for (final dto in dtos) SpaceAlbumFolder(id: dto.id, spaceId: dto.spaceId, parentId: dto.parentId, name: dto.name),
  ];
}
