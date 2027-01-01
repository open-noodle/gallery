import { withAlbumSpaceAccess } from '#lib/gallery/album/album-removal.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getUserConfigQuery } from '#lib/queries/config-user.query.ts';
import { getAssetActions, getAssetBulkActions } from '#lib/services/asset.service.ts';
import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { AlbumUserRole, SharedSpaceRole } from '@immich/sdk';
import { expect } from 'vitest';

test.beforeEach(async () => {
  authManager.setUser(factory.user({ id: 'actor', isAdmin: false }));
  authManager.setPreferences(factory.preferences());
  await queryClient.query(getUserConfigQuery());
});

test.afterEach(() => assetMultiSelectManager.clear());

const albumFor = (role: AlbumUserRole | 'none') => {
  const actor = factory.userSummary({ id: 'actor' });
  return factory.album({
    albumUsers: factory.albumUsers({
      owner: role === AlbumUserRole.Owner ? actor : factory.userSummary(),
      editors: role === AlbumUserRole.Editor ? [actor] : [],
      viewers: role === AlbumUserRole.Viewer ? [actor] : [],
    }),
    shared: true,
  });
};

const spaceFor = (role: SharedSpaceRole) =>
  factory.sharedSpace({
    albumCount: 1,
    members: [
      {
        role,
        userId: 'actor',
        name: 'Actor',
        email: 'actor@example.com',
        joinedAt: '2026-01-01T00:00:00Z',
        showInTimeline: false,
        sharePersonMetadata: false,
      },
    ],
  });

const albumRoles = [...Object.values(AlbumUserRole), 'none'] as const;
const spaces = [
  { space: 'none' as const, linked: true },
  ...Object.values(SharedSpaceRole).flatMap((space) => [
    { space, linked: true },
    { space, linked: false },
  ]),
];

test.for(albumRoles.flatMap((album) => spaces.map((space) => ({ album, ...space }))))(
  'Remove from album in photo and selection menus: album $album, space $space, linked $linked',
  ({ album, space, linked }) => {
    const target = albumFor(album);
    const memberships = space === 'none' ? [] : [spaceFor(space)];
    const link = factory.sharedSpaceLinkedAlbum({ id: linked ? target.id : 'unrelated' });
    const context = withAlbumSpaceAccess(target, 'actor', memberships, () => [link]);

    const albumEditor = album === AlbumUserRole.Owner || album === AlbumUserRole.Editor;
    const spaceEditor = linked && (space === SharedSpaceRole.Owner || space === SharedSpaceRole.Editor);
    const own = albumEditor || spaceEditor;
    const other = own && album !== 'none';
    const mine = factory.asset({ ownerId: 'actor' });
    const theirs = factory.asset({ ownerId: 'another' });

    for (const [asset, allowed] of [
      [mine, own],
      [theirs, other],
    ] as const) {
      assetMultiSelectManager.clear();
      assetMultiSelectManager.selectAsset(toTimelineAsset(asset));
      expect.soft(getAssetActions(() => '', asset, context).RemoveFromAlbum.$if?.(), asset.ownerId).toBe(allowed);
      expect.soft(getAssetBulkActions(() => '', context).RemoveFromAlbum.$if?.(), asset.ownerId).toBe(allowed);
    }

    assetMultiSelectManager.selectAsset(toTimelineAsset(mine));
    expect(getAssetBulkActions(() => '', context).RemoveFromAlbum.$if?.(), 'mixed selection').toBe(other);
  },
);

test.for(['unrelated', 'unavailable'])('denies access when the editable space album list is %s', (state) => {
  const target = albumFor(AlbumUserRole.Viewer);
  const viewer = spaceFor(SharedSpaceRole.Viewer);
  const editor = spaceFor(SharedSpaceRole.Editor);
  const link = factory.sharedSpaceLinkedAlbum({ id: target.id });
  const elsewhere = state === 'unrelated' ? [factory.sharedSpaceLinkedAlbum()] : undefined;
  const links = (id: string) => (id === viewer.id ? [link] : elsewhere);
  const context = withAlbumSpaceAccess(target, 'actor', [viewer, editor], links);
  const asset = factory.asset({ ownerId: 'actor' });
  assetMultiSelectManager.selectAsset(toTimelineAsset(asset));

  expect(getAssetActions(() => '', asset, context).RemoveFromAlbum.$if?.()).toBe(false);
  expect(getAssetBulkActions(() => '', context).RemoveFromAlbum.$if?.()).toBe(false);
});
