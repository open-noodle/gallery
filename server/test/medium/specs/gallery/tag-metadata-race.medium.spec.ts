import { Kysely } from 'kysely';
import { mkdtempDisposable, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { JobStatus } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { TagService } from 'src/services/tag.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB, newRandomImage } from 'test/utils.js';

/*
#1552: a tag added while the sidecar write or the metadata extraction of an earlier change is still running stays.
Every case starts from a changed description, as an edit in the app does.
*/

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = async (directory: string) => {
  const { sut: metadata, ctx } = newMediumService(MetadataService, {
    database,
    real: [
      AssetRepository,
      AssetJobRepository,
      ConfigRepository,
      MetadataRepository,
      StorageRepository,
      SystemMetadataRepository,
      TagRepository,
    ],
    mock: [EventRepository, LoggingRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  const tags = newMediumService(TagService, {
    database,
    real: [AccessRepository, AssetRepository, TagRepository],
    mock: [EventRepository, LoggingRepository, ResourceRepository],
  });
  tags.ctx.getMock(EventRepository).emit.mockResolvedValue();

  const { user } = await ctx.newUser();
  const originalPath = join(directory, 'photo.png');
  await writeFile(originalPath, newRandomImage());
  const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath });
  await ctx.newExif({ assetId: asset.id, description: 'Beach', lockedProperties: ['description'] });

  const id = asset.id;
  const auth = factory.auth({ user: { id: user.id } });
  const tagRepository = ctx.get(TagRepository);
  const tagId = async (value: string) => {
    const [tag] = await upsertTags(tagRepository, { userId: user.id, tags: [value] });
    return tag.id;
  };

  return {
    id,
    auth,
    metadata,
    files: ctx.get(MetadataRepository),
    tagRepository,
    tagId,
    tagService: tags.sut,
    addTag: async (value: string) => tags.sut.bulkTagAssets(auth, { tagIds: [await tagId(value)], assetIds: [id] }),
    removeTag: async (value: string) =>
      tags.sut.bulkUntagAssets(auth, { tagIds: [await tagId(value)], assetIds: [id] }),
    /** The tags the app shows, and the state the next jobs start from. */
    getTags: async () => {
      const rows = await database
        .selectFrom('tag_asset')
        .innerJoin('tag', 'tag.id', 'tag_asset.tagId')
        .select('tag.value')
        .where('tag_asset.assetId', '=', id)
        .orderBy('tag.value')
        .execute();
      const exif = await database
        .selectFrom('asset_exif')
        .select(['tags', 'lockedProperties'])
        .where('assetId', '=', id)
        .executeTakeFirstOrThrow();
      return {
        shown: rows.map(({ value }) => value),
        exif: (exif.tags ?? []).toSorted(),
        locked: exif.lockedProperties?.includes('tags') ?? false,
      };
    },
  };
};

type Context = Awaited<ReturnType<typeof setup>>;

/** Runs `change` while the next sidecar write is at work, after it has read what to write. */
const duringSidecarWrite = ({ files }: Context, change: () => Promise<unknown>) => {
  const writeTags = files.writeTags.bind(files);
  vi.spyOn(files, 'writeTags').mockImplementationOnce(async (path, tags) => {
    await change();
    await writeTags(path, tags);
  });
};

/** Runs `change` while the next extraction is at work, after it has read the files. */
const duringExtraction = ({ files }: Context, change: () => Promise<unknown>) => {
  const readTags = files.readTags.bind(files);
  let isFirst = true;
  vi.spyOn(files, 'readTags').mockImplementation(async (path) => {
    const tags = await readTags(path);
    if (isFirst && path.endsWith('.xmp')) {
      isFirst = false;
      await change();
    }
    return tags;
  });
};

const runJobs = async ({ id, metadata }: Context) => {
  await metadata.handleSidecarWrite({ id });
  await metadata.handleMetadataExtraction({ id, source: 'sidecar-write' });
};

describe('tags added right after another change', () => {
  it('keeps a tag added while the sidecar is written', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await test.addTag('first');
    duringSidecarWrite(test, () => test.addTag('second'));

    await runJobs(test);
    await expect(test.getTags()).resolves.toEqual({
      shown: ['first', 'second'],
      exif: ['first', 'second'],
      locked: true,
    });

    await runJobs(test);
    await expect(test.getTags()).resolves.toEqual({
      shown: ['first', 'second'],
      exif: ['first', 'second'],
      locked: false,
    });
  });

  it('keeps a tag whose row an extraction finds before anything else is done for it', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await runJobs(test);

    await test.tagRepository.upsertAssetIds([{ tagId: await test.tagId('first'), assetId: test.id }]);
    await test.metadata.handleMetadataExtraction({ id: test.id, source: 'sidecar-write' });

    await expect(test.getTags()).resolves.toEqual({ shown: ['first'], exif: ['first'], locked: true });
  });

  it('keeps a tag that is added and written to the sidecar while an older extraction runs', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await test.metadata.handleSidecarWrite({ id: test.id });
    duringExtraction(test, async () => {
      await test.addTag('first');
      await expect(test.metadata.handleSidecarWrite({ id: test.id })).resolves.toBe(JobStatus.Success);
    });

    await test.metadata.handleMetadataExtraction({ id: test.id, source: 'sidecar-write' });

    await expect(test.getTags()).resolves.toEqual({ shown: ['first'], exif: ['first'], locked: false });
  });

  it('keeps a tag that was waiting for its sidecar write when the extraction started', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await test.metadata.handleSidecarWrite({ id: test.id });
    await test.addTag('first');
    duringExtraction(test, () => test.metadata.handleSidecarWrite({ id: test.id }));

    await test.metadata.handleMetadataExtraction({ id: test.id, source: 'sidecar-write' });

    await expect(test.getTags()).resolves.toEqual({ shown: ['first'], exif: ['first'], locked: false });
  });

  it('does not bring back a tag that is removed while an older extraction runs', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await test.addTag('first');
    await test.metadata.handleSidecarWrite({ id: test.id });
    duringExtraction(test, async () => {
      await test.removeTag('first');
      await test.metadata.handleSidecarWrite({ id: test.id });
    });

    await test.metadata.handleMetadataExtraction({ id: test.id, source: 'sidecar-write' });

    await expect(test.getTags()).resolves.toEqual({ shown: [], exif: [], locked: false });
  });

  it('still takes over the tags of a sidecar changed outside Gallery', async () => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'gallery-tags-'));
    const test = await setup(directory.path);
    await test.addTag('first');
    await runJobs(test);
    // Adding a tag the photo has changes nothing: locking its tags would keep the next lines out for good.
    await test.addTag('first');
    await test.files.writeTags(`${join(directory.path, 'photo.png')}.xmp`, { TagsList: ['outside'] });

    await test.metadata.handleMetadataExtraction({ id: test.id });

    await expect(test.getTags()).resolves.toEqual({ shown: ['outside'], exif: ['outside'], locked: false });
  });
});
