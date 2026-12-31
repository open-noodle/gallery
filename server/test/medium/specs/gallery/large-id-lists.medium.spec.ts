import { Kysely, sql } from 'kysely';
import { randomUUID } from 'node:crypto';
import { AssetVisibility } from 'src/enum.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { ClassificationRepository } from 'src/repositories/classification.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { getKyselyConfig } from 'src/utils/database.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Postgres takes at most 65,534 parameters per statement. A list sent as one parameter per id (or several per row) made
// these calls throw on a large space, so its face rebuild never ran.
const ASSETS = 70_000;

describe('lists longer than the parameter limit', { timeout: 60_000 }, () => {
  let db: Kysely<DB>;
  let userId: string;
  let spaceId: string;
  let albumId: string;
  let tagId: string;
  let assetIds: string[];

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    userId = user.id;
    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${userId}::uuid, 'IMAGE', '/many/' || i, now(), now(), now(), decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'archive'
      FROM generate_series(1, ${ASSETS}::int) AS i
    `.execute(db);
    const assets = await db.selectFrom('asset').select('id').execute();
    assetIds = assets.map(({ id }) => id);

    const { space } = await ctx.newSharedSpace({ createdById: userId });
    spaceId = space.id;
    await ctx.newSharedSpaceMember({ spaceId, userId, role: 'owner' });
    const { album } = await ctx.newAlbum({ ownerId: userId });
    albumId = album.id;
    await ctx.newSharedSpaceAlbum({ spaceId, albumId });
    const { tag } = await ctx.newTag({ userId, value: 'Auto/Everything' });
    tagId = tag.id;
    await sql`INSERT INTO tag_asset ("tagId", "assetId") SELECT ${tagId}::uuid, id FROM asset`.execute(db);
  }, 120_000);

  it('adds photos to a space, and finds and forgets the ones in it', async () => {
    const sut = new SharedSpaceRepository(db);
    await expect(sut.getAssetIdsWithoutOtherSpacePath(spaceId, assetIds)).resolves.toHaveLength(ASSETS);
    await expect(sut.removePersonFacesByAssetIds(spaceId, assetIds)).resolves.toBeUndefined();

    const added = await sut.addAssets(assetIds.map((assetId) => ({ spaceId, assetId, addedById: userId })));
    expect(added).toHaveLength(ASSETS);
    await expect(sut.getAssetIdsWithoutOtherSpacePath(spaceId, assetIds)).resolves.toEqual([]);
  });

  it('checks access to photos of a space', async () => {
    await db
      .insertInto('shared_space_asset')
      .values({ spaceId, assetId: assetIds[0], addedById: userId })
      .onConflict((oc) => oc.doNothing())
      .execute();
    const { spaceAsset } = new AccessRepository(db);
    const requested = new Set(assetIds);

    for (const allowed of [
      await spaceAsset.checkSpaceAccess(userId, requested),
      await spaceAsset.checkSpaceAccessForSpace(userId, spaceId, requested),
      await spaceAsset.checkSpaceEditAccess(userId, requested),
    ]) {
      expect(allowed.has(assetIds[0])).toBe(true);
    }
  });

  // An array is one parameter whatever its length, and Postgres plans a reused statement for ten ids: an edit check of
  // 10,000 photos took several times as long from the sixth call on a connection.
  it('names each photo of an access or space path check, so the plan is made for that many', async () => {
    const parameterCounts: number[] = [];
    const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(db);
    const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
    url.pathname = `/${rows[0].name}`;
    const recorded = new Kysely<DB>({
      ...getKyselyConfig({ connectionType: 'url', url: url.href }),
      log: ({ query }) => void parameterCounts.push(query.parameters.length),
    });
    const { spaceAsset } = new AccessRepository(recorded);
    const requested = new Set(assetIds.slice(0, 1000));

    await spaceAsset.checkSpaceAccess(userId, requested);
    await spaceAsset.checkSpaceAccessForSpace(userId, spaceId, requested);
    await spaceAsset.checkSpaceEditAccess(userId, requested);
    await new SharedSpaceRepository(recorded).getAssetIdsWithoutOtherSpacePath(spaceId, [...requested]);
    // a Space with no people, so that only the lookup and the delete run
    await new SharedSpaceRepository(recorded).removePersonFacesByAssetIds(randomUUID(), [...requested]);
    await recorded.destroy();

    expect(parameterCounts).toHaveLength(6);
    for (const count of parameterCounts) {
      expect(count).toBeGreaterThanOrEqual(requested.size);
    }
  });

  it('contributes photos to an album of a space', async () => {
    const sut = new SpaceAlbumRepository(db);
    await sut.addContributedAssets(assetIds.map((assetId) => ({ albumId, assetId, spaceId, addedById: userId })));

    const { count } = await db
      .selectFrom('album_space_asset')
      .select((eb) => eb.fn.countAll().as('count'))
      .executeTakeFirstOrThrow();
    expect(Number(count)).toBe(ASSETS);
  });

  it('marks photos as favorites', async () => {
    await new AssetFavoriteRepository(db).addAll(userId, assetIds);

    const { count } = await db
      .selectFrom('asset_favorite')
      .select((eb) => eb.fn.countAll().as('count'))
      .executeTakeFirstOrThrow();
    expect(Number(count)).toBe(ASSETS);
  });

  it('removes a category from its photos and unarchives them', async () => {
    await new ClassificationRepository(db, LoggingRepository.create()).removeAutoTagAssignments('Everything');

    await expect(db.selectFrom('tag_asset').select('assetId').where('tagId', '=', tagId).execute()).resolves.toEqual(
      [],
    );
    const archived = await db
      .selectFrom('asset')
      .select('id')
      .where('visibility', '=', AssetVisibility.Archive)
      .execute();
    expect(archived).toEqual([]);
  });
});
