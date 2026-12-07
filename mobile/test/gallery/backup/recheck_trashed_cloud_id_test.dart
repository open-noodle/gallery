import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/infrastructure/repositories/local_asset.repository.dart';
import 'package:immich_mobile/utils/option.dart';

import '../../medium/repository_context.dart';

// A checksum adopted through an iCloud ID came from a server copy, not from the phone's file. When that copy is
// trashed, the phone must hash its own file again so it can upload its original.
void main() {
  late MediumRepositoryContext ctx;
  late LocalAssetRepository sut;
  late String userId;

  setUp(() async {
    ctx = MediumRepositoryContext();
    sut = LocalAssetRepository(ctx.db);
    userId = (await ctx.newUser()).id;
  });

  tearDown(() async {
    await ctx.dispose();
  });

  final trashedAt = DateTime(2026, 11, 7);

  /// A server copy carrying the phone item's iCloud ID, and the phone item holding that copy's checksum.
  Future<(String localId, String copyChecksum, String copyId)> adoptedCopy({
    DateTime? deletedAt,
    String? previousChecksum,
    String? localCloudId,
  }) async {
    final copy = await ctx.newRemoteAsset(ownerId: userId, deletedAt: deletedAt);
    final cloudId = await ctx.newRemoteAssetCloudId(id: copy.id);
    final local = await ctx.newLocalAsset(
      checksum: copy.checksum,
      previousChecksum: previousChecksum,
      iCloudId: localCloudId ?? cloudId.cloudId,
      createdAt: cloudId.createdAt,
      adjustmentTime: cloudId.adjustmentTime,
      latitude: cloudId.latitude,
      longitude: cloudId.longitude,
    );
    return (local.id, copy.checksum, copy.id);
  }

  test('forgets the checksum once the server copy is trashed, and does not adopt it again', () async {
    final (localId, copyChecksum, _) = await adoptedCopy(deletedAt: trashedAt);

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 1);
    await sut.reconcileHashesFromCloudId();

    final local = await ctx.db.managers.localAssetEntity.filter((e) => e.id.equals(localId)).getSingle();
    expect(local.checksum, isNull);
    expect(local.previousChecksum, '$kRecheckedChecksumPrefix$copyChecksum');
  });

  test('the next upload is not stacked onto the trashed copy', () async {
    final (localId, _, _) = await adoptedCopy(deletedAt: trashedAt);

    await sut.recheckHashesFromTrashedCloudIdMatches();

    expect(await sut.getPreviousRemoteId(localId), isNull);
  });

  test('happens once: hashing back to the trashed copy does not start it again', () async {
    final (localId, copyChecksum, _) = await adoptedCopy(deletedAt: trashedAt);
    await sut.recheckHashesFromTrashedCloudIdMatches();
    // the phone's file turned out to be the very same bytes
    await ctx.db.managers.localAssetEntity
        .filter((e) => e.id.equals(localId))
        .update((o) => o(checksum: .new(copyChecksum)));

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 0);
  });

  test('keeps the checksum while the server copy is not trashed', () async {
    await adoptedCopy();

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 0);
  });

  test('keeps the checksum of an item this phone uploaded itself', () async {
    final copy = await ctx.newRemoteAsset(ownerId: userId, deletedAt: trashedAt);
    final cloudId = await ctx.newRemoteAssetCloudId(id: copy.id);
    await ctx.newLocalAsset(checksum: copy.checksum, previousChecksum: copy.checksum, iCloudId: cloudId.cloudId);

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 0);
  });

  test('keeps the checksum while another server asset with it is not trashed', () async {
    final (_, copyChecksum, _) = await adoptedCopy(deletedAt: trashedAt);
    await ctx.newRemoteAsset(ownerId: userId, checksum: copyChecksum);

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 0);
  });

  test('keeps the checksum when the trashed asset carries another item\'s iCloud ID', () async {
    await adoptedCopy(deletedAt: trashedAt, localCloudId: 'another-item');

    expect(await sut.recheckHashesFromTrashedCloudIdMatches(), 0);
  });

  test('a trashed server asset is not adopted by an unhashed item', () async {
    final copy = await ctx.newRemoteAsset(ownerId: userId, deletedAt: trashedAt);
    final cloudId = await ctx.newRemoteAssetCloudId(id: copy.id);
    final local = await ctx.newLocalAsset(
      checksumOption: const Option.none(),
      iCloudId: cloudId.cloudId,
      createdAt: cloudId.createdAt,
      adjustmentTime: cloudId.adjustmentTime,
      latitude: cloudId.latitude,
      longitude: cloudId.longitude,
    );

    await sut.reconcileHashesFromCloudId();

    expect((await sut.getById(local.id))?.checksum, isNull);
  });
}
