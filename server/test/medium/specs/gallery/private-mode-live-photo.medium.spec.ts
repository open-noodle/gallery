/**
A Live Photo's video half is private with its still (specs/2026-12-27-private-mode-design.md, "Live Photos and
stacks"): the `asset_live_photo_private` trigger marks the video half when the metadata job links it to a private still.

Mutation-checked once: with the trigger's `WHERE EXISTS` turned into `WHERE NOT EXISTS`, the case fails.
*/
import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { insertPrivate } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

describe('a Live Photo in private mode', () => {
  it('makes a video half private when it is linked to a private still', async () => {
    const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    const newAsset = async (visibility = AssetVisibility.Timeline) => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility });
      return asset.id;
    };
    const video = await newAsset(AssetVisibility.Hidden);
    const privateStill = await newAsset();
    const otherVideo = await newAsset(AssetVisibility.Hidden);
    const plainStill = await newAsset();
    await insertPrivate(database, privateStill);

    const link = (stillId: string, videoId: string | null) =>
      database.updateTable('asset').set({ livePhotoVideoId: videoId }).where('id', '=', stillId).execute();
    await link(privateStill, video);
    // Control: a video half linked to an ordinary still stays ordinary.
    await link(plainStill, otherVideo);
    // Linking again, and unlinking, change nothing more.
    await link(privateStill, video);
    await link(privateStill, null);

    const rows = await database
      .selectFrom('asset_private')
      .select('assetId')
      .where('assetId', 'in', [video, privateStill, otherVideo, plainStill])
      .execute();
    expect(rows.map(({ assetId }) => assetId).toSorted()).toEqual([video, privateStill].toSorted());
  });
});
