/**
`GalleryAssetRepository.removeUnwrittenMotionVideo` against real rows. A metadata extraction creates the asset row of a
motion photo's video, counts its usage and links the still photo before the video's file is written; when that write
fails the row is removed again. The removal goes only while the row still names the path that was not written, the
still photo's link is cleared by its foreign key, and the usage is taken back in the same transaction.

The unit-level tests of the failed write are in `src/gallery/utils/backend-media-server.motion-video.spec.ts` and
`src/services/metadata.service.motion.gallery.spec.ts`.
*/
import { Kysely } from 'kysely';
import { AssetType, AssetVisibility } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: db,
    real: [],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.get(GalleryAssetRepository) };
};

const usage = 5000;
const size = 512;

/** A still photo linked to the row of its motion video, as the extraction leaves them before the write. */
const newMotionPhoto = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser({ quotaUsageInBytes: usage });
  const motionId = factory.uuid();
  const path = `encoded-video/${user.id}/${motionId.slice(0, 2)}/${motionId.slice(2, 4)}/${motionId}-MP.mp4`;
  const { asset: motion } = await ctx.newAsset({
    id: motionId,
    ownerId: user.id,
    type: AssetType.Video,
    visibility: AssetVisibility.Hidden,
    originalPath: path,
  });
  const { asset: still } = await ctx.newAsset({ ownerId: user.id, livePhotoVideoId: motion.id });
  return { user, motion, still, path };
};

// read straight off the rows: no projection between the write and the check
const getUsage = async (userId: string) => {
  const row = await db
    .selectFrom('user')
    .select('quotaUsageInBytes')
    .where('id', '=', userId)
    .executeTakeFirstOrThrow();
  return row.quotaUsageInBytes;
};
const getAsset = (assetId: string) =>
  db.selectFrom('asset').select(['id', 'livePhotoVideoId']).where('id', '=', assetId).executeTakeFirst();

describe(`${GalleryAssetRepository.name} removeUnwrittenMotionVideo`, () => {
  it('removes the row, unlinks the still photo and takes back the usage', async () => {
    const { ctx, sut } = setup();
    const { user, motion, still, path } = await newMotionPhoto(ctx);

    await expect(sut.removeUnwrittenMotionVideo({ id: motion.id, path, ownerId: user.id, usage: size })).resolves.toBe(
      true,
    );

    await expect(getAsset(motion.id)).resolves.toBeUndefined();
    await expect(getAsset(still.id)).resolves.toEqual({ id: still.id, livePhotoVideoId: null });
    await expect(getUsage(user.id)).resolves.toBe(usage - size);
  });

  it('unlinks every still photo that shares the row', async () => {
    const { ctx, sut } = setup();
    const { user, motion, still, path } = await newMotionPhoto(ctx);
    const { asset: other } = await ctx.newAsset({ ownerId: user.id, livePhotoVideoId: motion.id });

    await expect(sut.removeUnwrittenMotionVideo({ id: motion.id, path, ownerId: user.id, usage: size })).resolves.toBe(
      true,
    );

    await expect(getAsset(still.id)).resolves.toEqual({ id: still.id, livePhotoVideoId: null });
    await expect(getAsset(other.id)).resolves.toEqual({ id: other.id, livePhotoVideoId: null });
  });

  it('takes back nothing when no usage was counted', async () => {
    const { ctx, sut } = setup();
    const { user, motion, path } = await newMotionPhoto(ctx);

    await expect(sut.removeUnwrittenMotionVideo({ id: motion.id, path, ownerId: user.id, usage: 0 })).resolves.toBe(
      true,
    );

    await expect(getAsset(motion.id)).resolves.toBeUndefined();
    await expect(getUsage(user.id)).resolves.toBe(usage);
  });

  it('changes nothing when the row names another path', async () => {
    const { ctx, sut } = setup();
    const { user, motion, still } = await newMotionPhoto(ctx);

    await expect(
      sut.removeUnwrittenMotionVideo({
        id: motion.id,
        path: 'encoded-video/another-path-MP.mp4',
        ownerId: user.id,
        usage: size,
      }),
    ).resolves.toBe(false);

    await expect(getAsset(motion.id)).resolves.toEqual({ id: motion.id, livePhotoVideoId: null });
    await expect(getAsset(still.id)).resolves.toEqual({ id: still.id, livePhotoVideoId: motion.id });
    await expect(getUsage(user.id)).resolves.toBe(usage);
  });

  it('changes nothing when the row is already gone', async () => {
    const { ctx, sut } = setup();
    const { user, path } = await newMotionPhoto(ctx);

    await expect(
      sut.removeUnwrittenMotionVideo({ id: factory.uuid(), path, ownerId: user.id, usage: size }),
    ).resolves.toBe(false);

    await expect(getUsage(user.id)).resolves.toBe(usage);
  });

  it('leaves the rows of another owner alone', async () => {
    const { ctx, sut } = setup();
    const { user, motion, path } = await newMotionPhoto(ctx);
    const other = await newMotionPhoto(ctx);

    await sut.removeUnwrittenMotionVideo({ id: motion.id, path, ownerId: user.id, usage: size });

    await expect(getAsset(other.motion.id)).resolves.toEqual({ id: other.motion.id, livePhotoVideoId: null });
    await expect(getAsset(other.still.id)).resolves.toEqual({ id: other.still.id, livePhotoVideoId: other.motion.id });
    await expect(getUsage(other.user.id)).resolves.toBe(usage);
  });
});
