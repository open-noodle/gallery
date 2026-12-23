import { BadRequestException } from '@nestjs/common';
import { TagService } from 'src/services/tag.service.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// The endpoints the tag dialog calls, for a space Owner or Editor on a member's asset
// (specs/2026-08-14-space-editor-asset-permissions-design.md, section 4.8). Reading the assignments, tagging and
// untagging follow one rule: the caller's own assets plus those a space role lets them edit.
describe('TagService (Gallery): tag dialog endpoints', () => {
  let sut: TagService;
  let mocks: ServiceMocks;
  const editor = factory.auth({ user: { id: 'editor' } });

  /** `owned` pass the owner check, `editable` pass the space edit grant. */
  const grant = ({ owned = [], editable = [] }: { owned?: string[]; editable?: string[] }) => {
    mocks.access.asset.checkOwnerAccess.mockImplementation((_, ids) =>
      Promise.resolve(new Set(owned.filter((id) => ids.has(id)))),
    );
    mocks.access.spaceAsset.checkSpaceEditAccess.mockImplementation((_, ids) =>
      Promise.resolve(new Set(editable.filter((id) => ids.has(id)))),
    );
  };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(TagService));
    mocks.access.tag.checkOwnerAccess.mockImplementation((_, ids) =>
      Promise.resolve(new Set(['own-tag'].filter((id) => ids.has(id)))),
    );
    mocks.asset.getForUpdateTags.mockResolvedValue({ tags: [] });
    mocks.tag.deleteAssetIds.mockResolvedValue([]);
  });

  describe('getAllForAssets', () => {
    const assignments = [{ tagId: 'own-tag', assetIds: ['member-asset'] }];

    beforeEach(() => mocks.tag.getIdsForAssets.mockResolvedValue(assignments));

    it("answers a space Owner or Editor for a member's asset", async () => {
      grant({ editable: ['member-asset'] });

      await expect(sut.getAllForAssets(editor, ['member-asset'])).resolves.toEqual(assignments);
      expect(mocks.tag.getIdsForAssets).toHaveBeenCalledWith(['member-asset']);
    });

    it("answers for the caller's own and a member's asset in one selection", async () => {
      grant({ owned: ['own-asset'], editable: ['member-asset'] });

      await expect(sut.getAllForAssets(editor, ['own-asset', 'member-asset'])).resolves.toEqual(assignments);
    });

    it('refuses the whole request when one asset is not editable', async () => {
      grant({ owned: ['own-asset'], editable: ['member-asset'] });

      await expect(sut.getAllForAssets(editor, ['own-asset', 'member-asset', 'other-asset'])).rejects.toBeInstanceOf(
        BadRequestException,
      );
      expect(mocks.tag.getIdsForAssets).not.toHaveBeenCalled();
    });

    it('refuses a shared link session, even one of a space Editor', async () => {
      grant({ owned: ['member-asset'], editable: ['member-asset'] });
      const auth = factory.auth({ user: { id: 'editor' }, sharedLink: { id: 'link' } });

      await expect(sut.getAllForAssets(auth, ['member-asset'])).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.tag.getIdsForAssets).not.toHaveBeenCalled();
    });
  });

  describe('bulkUntagAssets', () => {
    it("removes the caller's own tag from a member's asset", async () => {
      grant({ editable: ['member-asset'] });
      mocks.tag.deleteAssetIds.mockResolvedValue([{ tagId: 'own-tag', assetId: 'member-asset' }]);

      await expect(
        sut.bulkUntagAssets(editor, { tagIds: ['own-tag'], assetIds: ['member-asset'] }),
      ).resolves.toMatchObject({ count: 1 });
      expect(mocks.tag.deleteAssetIds).toHaveBeenCalledWith(['own-tag'], ['member-asset']);
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetUntag', { assetId: 'member-asset' });
    });

    it("never passes on another user's tag or an asset the caller may not edit", async () => {
      grant({ editable: ['member-asset'] });

      await sut.bulkUntagAssets(editor, {
        tagIds: ['own-tag', 'owner-tag'],
        assetIds: ['member-asset', 'other-asset'],
      });

      expect(mocks.tag.deleteAssetIds).toHaveBeenCalledWith(['own-tag'], ['member-asset']);
    });

    it('leaves out every asset for a caller without an edit role', async () => {
      grant({});

      await expect(
        sut.bulkUntagAssets(editor, { tagIds: ['own-tag'], assetIds: ['member-asset'] }),
      ).resolves.toMatchObject({ count: 0 });
      expect(mocks.tag.deleteAssetIds).toHaveBeenCalledWith(['own-tag'], []);
      expect(mocks.event.emit).not.toHaveBeenCalled();
    });
  });
});
