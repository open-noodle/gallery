/**
The saves of a file that stays on disk because the bucket refused it, against real rows. The path of a converted video
or a person's thumbnail changes only while the row is still the one the job read: since then a storage migration can
have moved the old file to the bucket, or another job can have stored the same file there, and that path must survive.

The jobs themselves, with fakes of these rows, are in `src/gallery/utils/backend-media-server.bucket-outage.spec.ts`.
*/
import { Kysely } from 'kysely';
import { AssetFileType } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { ctx } = newMediumService(MetadataService, {
    database: defaultDatabase,
    real: [AssetRepository, AssetJobRepository, GalleryAssetRepository, PersonRepository],
    mock: [EventRepository, LoggingRepository, StorageRepository],
  });
  return { ctx, repository: ctx.get(GalleryAssetRepository) };
};

const files = (assetId: string) =>
  defaultDatabase
    .selectFrom('asset_file')
    .select(['type', 'path', 'isEdited'])
    .where('assetId', '=', assetId)
    .orderBy('path')
    .orderBy('type')
    .execute();

const savedPerson = (personGroupId: string) =>
  defaultDatabase
    .selectFrom('person')
    .select(['thumbnailPath', 'updatedAt'])
    .where('personGroupId', '=', personGroupId)
    .executeTakeFirstOrThrow();

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe(`${GalleryAssetRepository.name} saveFileIfUnchanged`, () => {
  const type = AssetFileType.EncodedVideo;
  const readPath = '/data/encoded-video/old.mp4';
  const path = '/data/encoded-video/new.mp4';
  const newerPath = 'encoded-video/new.mp4';

  const newVideo = async (ctx: ReturnType<typeof setup>['ctx'], savedPath: string | null) => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    if (savedPath) {
      await ctx.newAssetFile({ assetId: asset.id, type, path: savedPath });
    }
    return asset;
  };

  it('saves the path while the row names the one that was read', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, readPath);

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath, path })).resolves.toBe(true);

    await expect(files(assetId)).resolves.toEqual([{ type, path, isEdited: false }]);
  });

  it('confirms a path that stays the same', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, path);

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath: path, path })).resolves.toBe(true);

    await expect(files(assetId)).resolves.toEqual([{ type, path, isEdited: false }]);
  });

  it('keeps a path saved since the read', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, newerPath);

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath, path })).resolves.toBe(false);

    await expect(files(assetId)).resolves.toEqual([{ type, path: newerPath, isEdited: false }]);
  });

  it('inserts a row when there was none', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, null);

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath: null, path })).resolves.toBe(true);

    await expect(files(assetId)).resolves.toEqual([{ type, path, isEdited: false }]);
  });

  it('keeps a row inserted since the read', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, newerPath);

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath: null, path })).resolves.toBe(false);

    await expect(files(assetId)).resolves.toEqual([{ type, path: newerPath, isEdited: false }]);
  });

  it('leaves the trimmed video, files of other types and other videos alone', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, null);
    await ctx.newAssetFile({ assetId, type, path: readPath, isEdited: true });
    await ctx.newAssetFile({ assetId, type: AssetFileType.Preview, path: readPath });
    const { id: otherId } = await newVideo(ctx, readPath);
    const before = [await files(assetId), await files(otherId)];

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath, path })).resolves.toBe(false);

    expect([await files(assetId), await files(otherId)]).toEqual(before);
  });

  it('returns false for an asset deleted since the read', async () => {
    const { ctx, repository } = setup();
    const { id: assetId } = await newVideo(ctx, null);
    await defaultDatabase.deleteFrom('asset').where('id', '=', assetId).execute();

    await expect(repository.saveFileIfUnchanged({ assetId, type, readPath: null, path })).resolves.toBe(false);
  });
});

describe(`${StorageMigrationRepository.name} updatePersonThumbnailPath`, () => {
  const path = '/data/thumbs/person.webp';
  const longAgo = new Date('2020-01-01T00:00:00.000Z');

  const newPerson = async (thumbnailPath: string) => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, thumbnailPath, updatedAt: longAgo });
    return { personGroupId: person.personGroupId, repository: new StorageMigrationRepository(defaultDatabase) };
  };

  it("saves a person's first thumbnail, and leaves another person who has none alone", async () => {
    const { personGroupId, repository } = await newPerson('');
    const other = await newPerson('');

    await expect(repository.updatePersonThumbnailPath(personGroupId, '', path)).resolves.toBe(true);

    await expect(savedPerson(personGroupId)).resolves.toMatchObject({ thumbnailPath: path });
    await expect(savedPerson(other.personGroupId)).resolves.toEqual({ thumbnailPath: '', updatedAt: longAgo });
  });

  it('moves `updatedAt` for a path that stays the same, which tells clients to fetch the picture again', async () => {
    const { personGroupId, repository } = await newPerson(path);

    await expect(repository.updatePersonThumbnailPath(personGroupId, path, path)).resolves.toBe(true);

    const { thumbnailPath, updatedAt } = await savedPerson(personGroupId);
    expect(thumbnailPath).toBe(path);
    expect(updatedAt.getTime()).toBeGreaterThan(longAgo.getTime());
  });

  it('keeps a path saved since the read, and leaves the person as it was', async () => {
    const { personGroupId, repository } = await newPerson('thumbs/person.webp');

    await expect(repository.updatePersonThumbnailPath(personGroupId, path, path)).resolves.toBe(false);

    await expect(savedPerson(personGroupId)).resolves.toEqual({
      thumbnailPath: 'thumbs/person.webp',
      updatedAt: longAgo,
    });
  });
});
