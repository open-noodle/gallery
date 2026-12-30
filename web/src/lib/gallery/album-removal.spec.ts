import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getUserConfigQuery } from '#lib/queries/config-user.query.ts';
import { getAssetActions, getAssetBulkActions } from '#lib/services/asset.service.ts';
import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { expect } from 'vitest';

test.afterEach(() => assetMultiSelectManager.clear());

for (const { member, assetOwner, allowed } of [
  { member: 'owner', assetOwner: 'editor', allowed: true },
  { member: 'editor', assetOwner: 'owner', allowed: true },
  { member: 'viewer', assetOwner: 'viewer', allowed: false },
  { member: 'non-member', assetOwner: 'non-member', allowed: false },
]) {
  test(`checks album removal for ${member} with a photo owned by ${assetOwner}`, async () => {
    authManager.setUser(factory.user({ id: member }));
    authManager.setPreferences(factory.preferences());
    await queryClient.query(getUserConfigQuery());
    const album = factory.album({
      albumUsers: factory.albumUsers({
        owner: factory.user({ id: 'owner' }),
        editors: [factory.user({ id: 'editor' })],
        viewers: [factory.user({ id: 'viewer' })],
      }),
    });
    const asset = factory.asset({ ownerId: assetOwner });
    assetMultiSelectManager.selectAsset(toTimelineAsset(asset));

    expect(getAssetActions(() => '', asset, album).RemoveFromAlbum.$if?.()).toBe(allowed);
    expect(getAssetBulkActions(() => '', album).RemoveFromAlbum.$if?.()).toBe(allowed);
  });
}
