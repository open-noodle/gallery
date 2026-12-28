import { Kysely } from 'kysely';
import { mkdtempDisposable, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { AssetBulkUpdateDto, UpdateAssetDto } from 'src/dtos/asset.dto.js';
import { JobStatus } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB, newRandomImage } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const BERLIN = { city: 'Berlin', state: 'Land Berlin', country: 'Germany' };
const NONE = { latitude: null, longitude: null, city: null, state: null, country: null };

const setup = async (directory: string, original: { latitude: number; longitude: number } | null) => {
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
    mock: [EventRepository, LoggingRepository, MapRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(MapRepository).reverseGeocode.mockResolvedValue(BERLIN);
  const { sut: assets, ctx: assetsCtx } = newMediumService(AssetService, {
    database,
    real: [AccessRepository, AssetRepository, ConfigRepository, SharedSpaceRepository, SystemMetadataRepository],
    mock: [EventRepository, JobRepository, LoggingRepository, MapRepository, ResourceRepository, WebsocketRepository],
  });
  assetsCtx.getMock(EventRepository).emit.mockResolvedValue();
  assetsCtx.getMock(JobRepository).queue.mockResolvedValue();
  assetsCtx.getMock(JobRepository).queueAll.mockResolvedValue();
  assetsCtx.getMock(MapRepository).reverseGeocode.mockResolvedValue(BERLIN);

  const { user } = await ctx.newUser();
  const originalPath = join(directory, 'photo.png');
  await writeFile(originalPath, newRandomImage());
  if (original) {
    await ctx
      .get(MetadataRepository)
      .writeTags(originalPath, { GPSLatitude: original.latitude, GPSLongitude: original.longitude });
  }
  const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath });
  await ctx.newExif({ assetId: asset.id, make: 'Camera' });
  const auth = factory.auth({ user: { id: user.id } });

  return {
    id: asset.id,
    update: (dto: UpdateAssetDto) => assets.update(auth, asset.id, dto),
    updateAll: (dto: Omit<AssetBulkUpdateDto, 'ids'>) => assets.updateAll(auth, { ids: [asset.id], ...dto }),
    /** The two jobs an edit queues: the sidecar write, then the metadata re-read. */
    reread: async () => {
      await expect(metadata.handleSidecarWrite({ id: asset.id })).resolves.toBe(JobStatus.Success);
      await metadata.handleMetadataExtraction({ id: asset.id });
    },
    extract: () => metadata.handleMetadataExtraction({ id: asset.id }),
    location: () =>
      database
        .selectFrom('asset_exif')
        .select(['latitude', 'longitude', 'city', 'state', 'country'])
        .where('assetId', '=', asset.id)
        .executeTakeFirstOrThrow(),
  };
};

const accepts = (value: object) => UpdateAssetDto.schema.safeParse(value).success;

describe('clearing a location', () => {
  it.each(['update', 'updateAll'] as const)('empties the position and the place (%s)', async (method) => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'clear-location-'));
    const photo = await setup(directory.path, null);
    await photo[method]({ latitude: 52.5, longitude: 13.4 });
    await expect(photo.location()).resolves.toEqual({ latitude: 52.5, longitude: 13.4, ...BERLIN });

    await photo[method]({ latitude: null, longitude: null });

    await expect(photo.location()).resolves.toEqual(NONE);
  });

  it.each([
    ['without a position of its own', null],
    ['with a position of its own', { latitude: 48.8, longitude: 2.3 }],
  ])('stays cleared after a metadata re-read of an original %s', async (_, original) => {
    await using directory = await mkdtempDisposable(join(tmpdir(), 'clear-location-'));
    const photo = await setup(directory.path, original);
    await photo.extract();
    await expect(photo.location()).resolves.toMatchObject(original ?? NONE);
    await photo.update({ latitude: 52.5, longitude: 13.4 });
    await photo.reread();
    await expect(photo.location()).resolves.toMatchObject({ latitude: 52.5, longitude: 13.4 });

    await photo.update({ latitude: null, longitude: null });
    await photo.reread();
    await expect(photo.location()).resolves.toEqual(NONE);

    // an edit that leaves the location out does not bring it back, and a new location still takes
    await photo.update({ description: 'Beach' });
    await photo.reread();
    await expect(photo.location()).resolves.toEqual(NONE);
    await photo.update({ latitude: 52.5, longitude: 13.4 });
    await photo.reread();
    await expect(photo.location()).resolves.toMatchObject({ latitude: 52.5, longitude: 13.4 });
  });

  it('takes null only for both coordinates together', () => {
    expect(accepts({ latitude: null, longitude: null })).toBe(true);
    expect(accepts({})).toBe(true);
    expect(accepts({ latitude: null, longitude: 13.4 })).toBe(false);
    expect(accepts({ latitude: null })).toBe(false);
  });
});
