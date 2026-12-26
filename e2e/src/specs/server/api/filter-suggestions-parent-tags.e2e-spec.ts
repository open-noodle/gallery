import { LoginResponseDto, updateAsset } from '@immich/sdk';
import { app, asBearerAuth, utils } from 'src/utils.js';
import request from 'supertest';
import { beforeAll, describe, expect, it } from 'vitest';

// Parent tags in the filter panel (#891, specs/2026-12-26-parent-tags-in-filters-design.md): the list names every
// level above a tag on a listed photo, and a picked parent narrows the other lists by its whole branch.
describe('/search/suggestions/filters with nested tags', () => {
  let admin: LoginResponseDto;
  let travelId: string;

  beforeAll(async () => {
    await utils.resetDatabase();
    admin = await utils.adminSetup();

    const greece = await utils.createAsset(admin.accessToken);
    const italy = await utils.createAsset(admin.accessToken);
    await utils.waitForQueueFinish(admin.accessToken, 'metadataExtraction');

    const headers = asBearerAuth(admin.accessToken);
    await updateAsset({ id: greece.id, updateAssetDto: { rating: 5 } }, { headers });
    await updateAsset({ id: italy.id, updateAssetDto: { rating: 2 } }, { headers });
    // The rating's sidecar write re-runs metadata extraction, which would replace tags set before it ends.
    await utils.waitForQueueFinish(admin.accessToken, 'metadataExtraction');

    const [greeceTag, foodTag] = await utils.upsertTags(admin.accessToken, ['Travel/Europe/Greece', 'Food']);
    await utils.tagAssets(admin.accessToken, greeceTag.id, [greece.id]);
    await utils.tagAssets(admin.accessToken, foodTag.id, [italy.id]);
    const [travel] = await utils.upsertTags(admin.accessToken, ['Travel']);
    travelId = travel.id;
  }, 60_000);

  it('lists every level above a tag on a photo', async () => {
    const { body } = await request(app)
      .get('/search/suggestions/filters')
      .set('Authorization', `Bearer ${admin.accessToken}`)
      .expect(200);

    expect(body.tags.map(({ value }: { value: string }) => value)).toEqual([
      'Food',
      'Travel',
      'Travel/Europe',
      'Travel/Europe/Greece',
    ]);
  });

  it('narrows the other lists by a picked parent’s whole branch', async () => {
    const { body } = await request(app)
      .get(`/search/suggestions/filters?tagIds=${travelId}`)
      .set('Authorization', `Bearer ${admin.accessToken}`)
      .expect(200);

    expect(body.ratings).toEqual([5]);
  });
});
