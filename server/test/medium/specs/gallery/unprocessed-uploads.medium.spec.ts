/**
Which assets the nightly run takes for uploads that were never processed, against real rows: those of the period whose
metadata was never extracted, and no photo of an external library or in the trash.

What the nightly run does with them is tested in `src/gallery/services/gallery-base.service.spec.ts`.
*/
import { Kysely } from 'kysely';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const period = { after: new Date('2026-12-24T00:00:00.000Z'), before: new Date('2026-12-30T23:00:00.000Z') };
const createdAt = new Date('2026-12-30T22:59:59.000Z');

const setup = async () => {
  const { ctx } = newMediumService(MetadataService, {
    database: defaultDatabase,
    real: [AssetRepository, GalleryAssetRepository],
    mock: [LoggingRepository],
  });
  const { user } = await ctx.newUser();

  return {
    ctx,
    user,
    /** whether the nightly run finds the asset, which has a row for its jobs unless `metadataExtractedAt` is undefined */
    isFound: async (dto: Parameters<typeof ctx.newAsset>[0], metadataExtractedAt?: Date | null) => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, createdAt, ...dto });
      if (metadataExtractedAt !== undefined) {
        await defaultDatabase
          .insertInto('asset_job_status')
          .values({ assetId: asset.id, metadataExtractedAt })
          .execute();
      }
      const found = await Array.fromAsync(ctx.get(GalleryAssetRepository).streamUnprocessedUploads(period));
      return found.some(({ id }) => id === asset.id);
    },
  };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe(`${GalleryAssetRepository.name} streamUnprocessedUploads`, () => {
  it('finds an upload that no job has run for, and one whose metadata job never finished', async () => {
    const { isFound } = await setup();

    await expect(isFound({})).resolves.toBe(true);
    await expect(isFound({}, null)).resolves.toBe(true);
  });

  it('leaves an upload whose metadata was extracted', async () => {
    const { isFound } = await setup();

    await expect(isFound({}, new Date('2026-12-30T23:00:00.000Z'))).resolves.toBe(false);
  });

  it('leaves uploads from before and after the period', async () => {
    const { isFound } = await setup();

    await expect(isFound({ createdAt: new Date('2026-12-23T23:59:59.000Z') })).resolves.toBe(false);
    await expect(isFound({ createdAt: new Date('2026-12-30T23:00:01.000Z') })).resolves.toBe(false);
  });

  it('leaves a photo of an external library and one in the trash', async () => {
    const { ctx, isFound, user } = await setup();
    const { library } = await ctx.newLibrary({ ownerId: user.id });

    await expect(isFound({ libraryId: library.id, isExternal: true })).resolves.toBe(false);
    await expect(isFound({ deletedAt: new Date('2026-12-30T23:00:00.000Z') })).resolves.toBe(false);
  });
});
