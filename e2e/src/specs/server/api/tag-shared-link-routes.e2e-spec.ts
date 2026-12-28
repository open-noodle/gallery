import { SharedLinkType } from '@immich/sdk';
import { buildSpaceContext, type SpaceContext } from 'src/actors.js';
import { app, asBearerAuth, utils } from 'src/utils.js';
import request from 'supertest';
import { beforeAll, describe, expect, it } from 'vitest';

// specs/2026-12-11-tag-non-owner-owner-metadata-design.md, "Authorization": a shared link session never reaches the tag
// routes, so it can neither change a tag link nor, through one, the asset owner's metadata. None of the tag routes is a
// shared-link route, so the auth guard answers 403 before the service runs. The medium matrix covers the service side.
describe('tag routes for a shared link session', () => {
  let ctx: SpaceContext;
  let key: string;
  let tagId: string;

  beforeAll(async () => {
    await utils.resetDatabase();
    ctx = await buildSpaceContext();

    // The space editor's own tag, on a space photo another member owns.
    const [tag] = await utils.upsertTags(ctx.spaceEditor.token!, ['Editor/Tagged']);
    tagId = tag.id;
    const tagged = await request(app)
      .put('/tags/assets')
      .set(asBearerAuth(ctx.spaceEditor.token!))
      .send({ tagIds: [tagId], assetIds: [ctx.spaceAssetId] });
    expect(tagged.status).toBe(200);

    // A link the same editor made from the space for that photo.
    const link = await utils.createSharedLink(ctx.spaceEditor.token!, {
      type: SharedLinkType.Individual,
      assetIds: [ctx.spaceAssetId],
      spaceId: ctx.spaceId,
    });
    key = link.key;
  });

  it.each([
    [
      'PUT /tags/assets',
      () =>
        request(app)
          .put(`/tags/assets?key=${key}`)
          .send({ tagIds: [tagId], assetIds: [ctx.spaceAssetId] }),
    ],
    [
      'PUT /tags/:id/assets',
      () =>
        request(app)
          .put(`/tags/${tagId}/assets?key=${key}`)
          .send({ ids: [ctx.spaceAssetId] }),
    ],
    [
      'DELETE /tags/:id/assets',
      () =>
        request(app)
          .delete(`/tags/${tagId}/assets?key=${key}`)
          .send({ ids: [ctx.spaceAssetId] }),
    ],
    ['PUT /tags/:id', () => request(app).put(`/tags/${tagId}?key=${key}`).send({ name: 'Renamed' })],
    ['DELETE /tags/:id', () => request(app).delete(`/tags/${tagId}?key=${key}`)],
  ])('%s answers 403', async (_route, send) => {
    const { status } = await send();
    expect(status).toBe(403);
  });

  it('leaves the tag and its link on the photo as they were', async () => {
    const tag = await request(app).get(`/tags/${tagId}`).set(asBearerAuth(ctx.spaceEditor.token!));
    expect(tag.status).toBe(200);
    expect(tag.body).toEqual(expect.objectContaining({ id: tagId, value: 'Editor/Tagged' }));

    const asset = await request(app).get(`/assets/${ctx.spaceAssetId}`).set(asBearerAuth(ctx.spaceOwner.token!));
    expect(asset.status).toBe(200);
    expect(asset.body.tags).toEqual(expect.arrayContaining([expect.objectContaining({ id: tagId })]));
  });
});
