/**
Processing and private mode (specs/2026-12-27-private-mode-design.md, "Who may see or act on a private photo", case 2).
A job reads a photo for its own sake and treats a private one like any other; only what is shown is decided by private
mode. Each test runs the real query twice: as the job does (`PROCESSING`) and in the strict form, which must hide the
photo, so the test proves the private photo is really there to be left out. Most jobs never reach the check at all;
these are the job reads that do (the `PROCESSING` call sites), but for the admin's per-user counts
(private-mode-like-locked-folder) and the library manifest (the canary sweep).

Mutation-checked once: with `PROCESSING` dropped from the themed-memories search, the stack repair and the Cleanup
quality analysis, their tests failed. The storage template's call is held by the viewer gate (test/gallery/private-viewer-gate.ts), which fails
if it stops passing `PROCESSING`; the test here pins what that argument does.
*/
import { Kysely } from 'kysely';
import { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetType, AssetVisibility } from 'src/enum.js';
import { CleanupRepository, withCleanupScope } from 'src/gallery/repositories/cleanup.repository.js';
import { GalleryStackService } from 'src/gallery/services/gallery-stack.service.js';
import { MemoryThemeSearchAdapter } from 'src/gallery/services/memory-rules/theme-search.adapter.js';
import { PROCESSING } from 'src/gallery/utils/asset-private.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { DB } from 'src/schema/index.js';
import { insertPrivate } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () =>
  newMediumService(GalleryStackService, {
    database,
    real: [AlbumRepository, AssetRepository, CleanupRepository, SearchRepository, StackRepository],
    mock: [LoggingRepository],
  });

const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

describe('themed memories', () => {
  it('search the private photos too', async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const localDateTime = new Date('2024-06-15T12:00:00.000Z');
    const ids: string[] = [];
    for (const isPrivate of [false, true]) {
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        type: AssetType.Image,
        visibility: AssetVisibility.Timeline,
        localDateTime,
        fileCreatedAt: localDateTime,
      });
      await ctx.newExif({ assetId: asset.id, dateTimeOriginal: localDateTime });
      await database.insertInto('smart_search').values({ assetId: asset.id, embedding }).execute();
      if (isPrivate) {
        await insertPrivate(database, asset.id);
      }
      ids.push(asset.id);
    }
    const [ordinary, secret] = ids;

    const adapter = new MemoryThemeSearchAdapter(
      { encodeText: vi.fn() },
      ctx.get(SearchRepository),
      () => Promise.resolve({ memories: { themeMaxDistance: 2 } } as SystemConfig),
      { warn: vi.fn() },
    );
    const found = await adapter.searchByEmbedding({
      ownerId: user.id,
      embedding,
      takenAfter: new Date('2024-06-01T00:00:00.000Z'),
      takenBefore: new Date('2024-06-30T00:00:00.000Z'),
      size: 10,
    });
    expect(found.map(({ id }) => id).toSorted()).toEqual([ordinary, secret].toSorted());

    const strict = await ctx
      .get(SearchRepository)
      .searchSmart(
        { page: 1, size: 10 },
        { embedding, userIds: [user.id], type: AssetType.Image, visibility: AssetVisibility.Timeline, maxDistance: 2 },
      );
    expect(strict.items.map(({ id }) => id)).toEqual([ordinary]);
  });
});

describe('the storage template', () => {
  it("reads an album's dates over its private photos too", async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: user.id });
    const dates = ['2020-01-10T12:00:00.000Z', '2021-05-20T12:00:00.000Z'];
    const [earliest] = await Promise.all(
      dates.map(async (date) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime: new Date(date) });
        await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
        return asset;
      }),
    );
    await insertPrivate(database, earliest.id);

    const [processing] = await ctx.get(AlbumRepository).getMetadataForIds([album.id], { privateViewer: PROCESSING });
    expect(processing.startDate?.toISOString().slice(0, 10)).toBe('2020-01-10');

    const [strict] = await ctx.get(AlbumRepository).getMetadataForIds([album.id]);
    expect(strict.startDate?.toISOString().slice(0, 10)).toBe('2021-05-20');
  });
});

describe("Cleanup's quality analysis", () => {
  it('queues the private photos too', async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const { asset: ordinary } = await ctx.newAsset({ ownerId: user.id });
    const { asset: secret } = await ctx.newAsset({ ownerId: user.id });
    await insertPrivate(database, secret.id);

    const queued: string[] = [];
    for await (const { id } of ctx.get(CleanupRepository).streamAssetsForQualityAnalysis(true)) {
      queued.push(id);
    }
    expect(queued.filter((id) => id === ordinary.id || id === secret.id).toSorted()).toEqual(
      [ordinary.id, secret.id].toSorted(),
    );

    const strict = await withCleanupScope(database.selectFrom('asset').select('asset.id'), user.id).execute();
    expect(strict.map(({ id }) => id)).toEqual([ordinary.id]);
  });
});

describe('a stack whose primary is trashed', () => {
  it.each([
    ['no photo is private (control)', 'none'],
    ['the trashed primary is private (control: it is no candidate either way)', 'primary'],
    ['the next member is private', 'next'],
  ])('gets a new primary when %s', async (_label, which) => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { asset: primary } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date('2024-01-01') });
    const { asset: next } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date('2024-01-02') });
    // A stack lists its members through their EXIF rows.
    await ctx.newExif({ assetId: primary.id, make: 'Canon' });
    await ctx.newExif({ assetId: next.id, make: 'Canon' });
    const { stack } = await ctx.newStack({ ownerId: user.id }, [primary.id, next.id]);
    if (which !== 'none') {
      await insertPrivate(database, which === 'primary' ? primary.id : next.id);
    }
    await database.updateTable('asset').set({ deletedAt: new Date() }).where('id', '=', primary.id).execute();

    await sut.onAssetsTrash({ assetIds: [primary.id] } as never);

    await expect(
      database.selectFrom('stack').select('primaryAssetId').where('id', '=', stack.id).executeTakeFirstOrThrow(),
    ).resolves.toEqual({ primaryAssetId: next.id });
  });
});
