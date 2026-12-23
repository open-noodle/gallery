import { JobName } from 'src/enum.js';
import { ownAssetIds } from 'src/gallery/utils/tag-owner-metadata.js';
import { TagService } from 'src/services/tag.service.js';
import { tagStub } from 'test/fixtures/tag.stub.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// specs/2026-12-11-tag-non-owner-owner-metadata-design.md: a tag change on an asset the caller does not own leaves the
// owner's metadata alone (no exif write, no lock), while the events and the sidecar job stay as they are.
describe('tag owner metadata', () => {
  let sut: TagService;
  let mocks: ServiceMocks;
  const editor = factory.auth({ user: { id: 'editor' } });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(TagService));
    mocks.access.tag.checkOwnerAccess.mockResolvedValue(new Set(['tag-1']));
    mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
    mocks.asset.getForUpdateTags.mockResolvedValue({ tags: [{ value: 'owner-tag' }] });
    mocks.event.emit.mockResolvedValue();
  });

  describe('ownAssetIds', () => {
    it('asks for pure ownership, so Locked assets of the caller count as theirs', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await expect(ownAssetIds(mocks.access as never, editor, ['asset-1', 'asset-2'])).resolves.toEqual(
        new Set(['asset-1']),
      );
      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith('editor', new Set(['asset-1', 'asset-2']), true);
    });
  });

  it("tagging a member's asset writes no exif but still emits AssetTag", async () => {
    mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-1']));
    mocks.tag.upsertAssetIds.mockResolvedValue([{ tagId: 'tag-1', assetId: 'asset-1' }]);

    await sut.bulkTagAssets(editor, { tagIds: ['tag-1'], assetIds: ['asset-1'] });

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.event.emit).toHaveBeenCalledWith('AssetTag', { assetId: 'asset-1', userId: 'editor' });
  });

  it('removing own tag from an asset someone else owns writes no exif but still emits AssetUntag', async () => {
    mocks.tag.getAssetIds.mockResolvedValue(new Set(['asset-1']));
    mocks.tag.removeAssetIds.mockResolvedValue();

    await expect(sut.removeAssets(editor, 'tag-1', { ids: ['asset-1'] })).resolves.toEqual([
      { id: 'asset-1', success: true },
    ]);

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.event.emit).toHaveBeenCalledWith('AssetUntag', { assetId: 'asset-1' });
  });

  it("removing own tag from a member's asset in the tag dialog writes no exif but still emits AssetUntag", async () => {
    mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-1']));
    mocks.tag.deleteAssetIds.mockResolvedValue([{ tagId: 'tag-1', assetId: 'asset-1' }]);

    await expect(sut.bulkUntagAssets(editor, { tagIds: ['tag-1'], assetIds: ['asset-1'] })).resolves.toEqual({
      count: 1,
    });

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.event.emit).toHaveBeenCalledWith('AssetUntag', { assetId: 'asset-1' });
  });

  it('renaming own tag updates only the caller-owned assets and still queues the sidecar job for all', async () => {
    mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['own-asset']));
    mocks.tag.get.mockResolvedValue(tagStub.tag);
    mocks.tag.update.mockResolvedValue(tagStub.colorCreate);
    mocks.tag.getAssetIdsByTagId.mockResolvedValue(['own-asset', 'member-asset']);

    await sut.update(editor, 'tag-1', { name: 'renamed' });

    expect(mocks.asset.upsertExif).toHaveBeenCalledTimes(1);
    expect(mocks.asset.upsertExif).toHaveBeenCalledWith(
      expect.objectContaining({ exif: expect.objectContaining({ assetId: 'own-asset' }) }),
    );
    expect(mocks.job.queueAll).toHaveBeenCalledWith([
      { name: JobName.SidecarWrite, data: { id: 'own-asset' } },
      { name: JobName.SidecarWrite, data: { id: 'member-asset' } },
    ]);
  });

  it('deleting own tag writes no exif for an asset someone else owns', async () => {
    mocks.tag.get.mockResolvedValue(tagStub.tag);
    mocks.tag.delete.mockResolvedValue();
    mocks.tag.getAssetIdsByTagId.mockResolvedValue(['member-asset']);

    await sut.remove(editor, 'tag-1');

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SidecarWrite, data: { id: 'member-asset' } }]);
  });

  it("keeps the owner's own tag change exactly as upstream: exif written with tags locked", async () => {
    mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
    mocks.tag.upsertAssetIds.mockResolvedValue([{ tagId: 'tag-1', assetId: 'asset-1' }]);

    await sut.bulkTagAssets(editor, { tagIds: ['tag-1'], assetIds: ['asset-1'] });

    expect(mocks.asset.upsertExif).toHaveBeenCalledWith({
      exif: { assetId: 'asset-1', lockedProperties: ['tags'], tags: ['owner-tag'] },
      lockedPropertiesBehavior: 'append',
    });
  });
});
