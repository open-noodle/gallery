import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { ClassificationRepository } from 'src/repositories/classification.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;
beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [TagRepository, ClassificationRepository],
    mock: [LoggingRepository],
  });
  return { ctx, tags: ctx.get(TagRepository), classifier: ctx.get(ClassificationRepository) };
};

const stamp = async (id: string) =>
  (await database.selectFrom('asset').select(['updatedAt', 'updateId']).where('id', '=', id).executeTakeFirstOrThrow());

const members = async (id: string) =>
  (await database.selectFrom('tag_asset').innerJoin('tag', 'tag.id', 'tag_asset.tagId')
    .select('tag.value').where('tag_asset.assetId', '=', id).orderBy('tag.value').execute()).map(({ value }) => value);

describe('native keyword change cursor and metadata ownership', () => {
  it('advances the cursor only for an actual tag membership change', async () => {
    const { ctx, tags } = setup();
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { asset: other } = await ctx.newAsset({ ownerId: user.id });
    const [tag] = await upsertTags(tags, { userId: user.id, tags: ['Auto/CategoryA'] });
    const before = await stamp(asset.id);
    const otherBefore = await stamp(other.id);
    const assignment = [{ assetId: asset.id, tagId: tag.id }];
    await tags.upsertAssetIds(assignment);
    const afterAdd = await stamp(asset.id);
    expect(afterAdd.updateId).not.toEqual(before.updateId);
    await tags.upsertAssetIds(assignment);
    expect(await stamp(asset.id)).toEqual(afterAdd);
    expect(await stamp(other.id)).toEqual(otherBefore);
    await tags.deleteAssetIds([tag.id], [asset.id]);
    const afterRemove = await stamp(asset.id);
    expect(afterRemove.updateId).not.toEqual(afterAdd.updateId);
    await tags.deleteAssetIds([tag.id], [asset.id]);
    expect(await stamp(asset.id)).toEqual(afterRemove);
    expect(await members(asset.id)).toEqual([]);
  });

  it('keeps Auto tags and other users’ tags on a metadata refresh and is idempotent', async () => {
    const { ctx, tags } = setup();
    const { user } = await ctx.newUser();
    const { user: editor } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const [auto, old, next] = await upsertTags(tags, { userId: user.id, tags: ['Auto/CategoryA', 'KeywordA', 'KeywordB'] });
    const [shared] = await upsertTags(tags, { userId: editor.id, tags: ['SharedKeyword'] });
    await tags.upsertAssetIds([auto, old, shared].map((tag) => ({ assetId: asset.id, tagId: tag.id })));
    await tags.replaceAssetTags(asset.id, [next.id], true);
    expect(await members(asset.id)).toEqual(['Auto/CategoryA', 'KeywordB', 'SharedKeyword']);
    const refreshed = await stamp(asset.id);
    await tags.replaceAssetTags(asset.id, [next.id], true);
    expect(await stamp(asset.id)).toEqual(refreshed);
    await tags.replaceAssetTags(asset.id, [], true);
    expect(await members(asset.id)).toEqual(['Auto/CategoryA', 'SharedKeyword']);
    await tags.replaceAssetTags(asset.id, []);
    expect(await members(asset.id)).toEqual(['SharedKeyword']);
  });

  it('signals removal of a classifier category without changing unrelated assets', async () => {
    const { ctx, tags, classifier } = setup();
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
    const { asset: other } = await ctx.newAsset({ ownerId: user.id });
    const [tag] = await upsertTags(tags, { userId: user.id, tags: ['Auto/TestCategory'] });
    await tags.upsertAssetIds([{ assetId: asset.id, tagId: tag.id }]);
    const before = await stamp(asset.id);
    const otherBefore = await stamp(other.id);
    await classifier.removeAutoTagAssignments('TestCategory');
    expect(await members(asset.id)).toEqual([]);
    expect((await stamp(asset.id)).updateId).not.toEqual(before.updateId);
    expect(await stamp(other.id)).toEqual(otherBefore);
  });
});
