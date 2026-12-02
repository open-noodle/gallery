import 'dart:async';

import 'package:flutter/services.dart';
import 'package:immich_mobile/constants/constants.dart';
import 'package:immich_mobile/domain/models/album/local_album.model.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/extensions/platform_extensions.dart';
import 'package:immich_mobile/infrastructure/repositories/local_album.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/local_asset.repository.dart';
import 'package:immich_mobile/infrastructure/repositories/trashed_local_asset.repository.dart';
import 'package:immich_mobile/platform/native_sync_api.g.dart';
import 'package:logging/logging.dart';

const String _kHashCancelledCode = "HASH_CANCELLED";

/// Fork: the error the iOS side gives a file that is only in iCloud when hashing without network access. Matches
/// onlyInICloudError in MessagesImpl.swift.
const String kHashErrorOnlyInICloud = "Only in iCloud";

class HashService {
  final int _batchSize;
  final LocalAlbumRepository _localAlbumRepository;
  final LocalAssetRepository _localAssetRepository;
  final TrashedLocalAssetRepository _trashedLocalAssetRepository;
  final NativeSyncApi _nativeSyncApi;
  final Completer<void>? _cancellation;
  final _log = Logger('HashService');
  bool _allowNetworkAccess = true;
  int _onlyInICloud = 0;

  HashService({
    required this._localAlbumRepository,
    required this._localAssetRepository,
    required this._trashedLocalAssetRepository,
    required this._nativeSyncApi,
    this._cancellation,
    int? batchSize,
  }) : _batchSize = batchSize ?? kBatchHashFileLimit {
    // Stop the in-flight native hash call promptly on cancellation; the loops
    // below also observe [isCancelled] to bail between batches.
    unawaited(_cancellation?.future.then((_) => _nativeSyncApi.cancelHashing().onError(_log.warning)));
  }

  bool get isCancelled => _cancellation?.isCompleted ?? false;

  /// [allowNetworkAccess] false hashes only files on the phone. Fork: the continued backup leaves files that are only in
  /// iCloud to the upload, which fingerprints them from its own download instead of downloading each one twice.
  Future<void> hashAssets({bool allowNetworkAccess = true}) async {
    _log.info("Starting hashing of assets${allowNetworkAccess ? '' : ' on the phone'}");
    final Stopwatch stopwatch = Stopwatch()..start();
    _allowNetworkAccess = allowNetworkAccess;
    _onlyInICloud = 0;
    try {
      final rechecked = await _localAssetRepository.recheckHashesFromTrashedCloudIdMatches();
      if (rechecked > 0) {
        _log.info("Hashing $rechecked assets again: the server copy their checksum came from is in the trash");
      }
      // Migrate hashes from cloud ID to local ID so we don't have to re-hash them
      await _localAssetRepository.reconcileHashesFromCloudId();

      // Sorted by backupSelection followed by isCloud
      final localAlbums = await _localAlbumRepository.getBackupAlbums();

      for (final album in localAlbums) {
        if (isCancelled) {
          _log.warning("Hashing cancelled. Stopped processing albums.");
          break;
        }

        final assetsToHash = await _localAlbumRepository.getAssetsToHash(album.id);
        if (assetsToHash.isNotEmpty) {
          await _hashAssets(album, assetsToHash);
        }
      }
      if (CurrentPlatform.isAndroid && localAlbums.isNotEmpty) {
        final backupAlbumIds = localAlbums.map((e) => e.id);
        final trashedToHash = await _trashedLocalAssetRepository.getAssetsToHash(backupAlbumIds);
        if (trashedToHash.isNotEmpty) {
          final pseudoAlbum = LocalAlbum(id: '-pseudoAlbum', name: 'Trash', updatedAt: DateTime.now());
          await _hashAssets(pseudoAlbum, trashedToHash, isTrashed: true);
        }
      }
    } on PlatformException catch (e, s) {
      if (e.code == _kHashCancelledCode) {
        _log.warning("Hashing cancelled by platform");
        return;
      }
      _log.severe("Native hashing failed: ${e.code}", e, s);
    } catch (e, s) {
      _log.severe("Error during hashing", e, s);
    }

    stopwatch.stop();
    if (_onlyInICloud > 0) {
      _log.info("Left $_onlyInICloud files that are only in iCloud for the upload to fingerprint");
    }
    _log.info("Hashing took - ${stopwatch.elapsedMilliseconds}ms");
  }

  /// Processes a list of [LocalAsset]s, storing their hash and updating the assets in the DB
  /// with hash for those that were successfully hashed. Hashes are looked up in a table
  /// [LocalAssetHashEntity] by local id. Only missing entries are newly hashed and added to the DB.
  Future<void> _hashAssets(LocalAlbum album, List<LocalAsset> assetsToHash, {bool isTrashed = false}) async {
    final toHash = <String, LocalAsset>{};

    for (final asset in assetsToHash) {
      if (isCancelled) {
        _log.warning("Hashing cancelled. Stopped processing assets.");
        return;
      }

      toHash[asset.id] = asset;
      if (toHash.length == _batchSize) {
        await _processBatch(album, toHash, isTrashed);
        toHash.clear();
      }
    }

    await _processBatch(album, toHash, isTrashed);
  }

  /// Processes a batch of assets.
  Future<void> _processBatch(LocalAlbum album, Map<String, LocalAsset> toHash, bool isTrashed) async {
    if (toHash.isEmpty) {
      return;
    }

    _log.fine("Hashing ${toHash.length} files");

    final hashed = <String, String>{};
    final hashResults = await _nativeSyncApi.hashAssets(
      toHash.keys.toList(),
      allowNetworkAccess: _allowNetworkAccess && album.backupSelection == BackupSelection.selected,
    );
    assert(
      hashResults.length == toHash.length,
      "Hashes length does not match toHash length: ${hashResults.length} != ${toHash.length}",
    );

    for (int i = 0; i < hashResults.length; i++) {
      if (isCancelled) {
        _log.warning("Hashing cancelled. Stopped processing batch.");
        return;
      }

      final hashResult = hashResults[i];
      if (hashResult.hash != null) {
        hashed[hashResult.assetId] = hashResult.hash!;
      } else if (hashResult.error == kHashErrorOnlyInICloud) {
        _onlyInICloud++;
      } else {
        final asset = toHash[hashResult.assetId];
        _log.warning(
          "Failed to hash asset with id: ${hashResult.assetId}, name: ${asset?.name}, createdAt: ${asset?.createdAt}, from album: ${album.name}. Error: ${hashResult.error ?? "unknown"}",
        );
      }
    }

    _log.fine("Hashed ${hashed.length}/${toHash.length} assets");
    if (isTrashed) {
      await _trashedLocalAssetRepository.updateHashes(hashed);
    } else {
      await _localAssetRepository.updateHashes(hashed);
    }
  }
}
