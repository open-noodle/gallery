import {
  addAssetsToAlbum,
  AlbumUserRole,
  AssetOrder,
  getAlbumInfo,
  type LoginResponseDto,
  SharedSpaceRole,
  updateMember,
} from '@immich/sdk';
import { expect, test } from '@playwright/test';
import { createUserDto } from 'src/fixtures.js';
import { thumbnailUtils } from 'src/gallery-timeline.js';
import { asBearerAuth, utils } from 'src/utils.js';

test.describe('Shared album permissions', () => {
  let owner: LoginResponseDto;
  let editor: LoginResponseDto;
  let viewer: LoginResponseDto;

  test.beforeAll(async () => {
    utils.initSdk();
    await utils.resetDatabase();
    owner = await utils.adminSetup();
    editor = await utils.userSetup(owner.accessToken, createUserDto.user1);
    viewer = await utils.userSetup(owner.accessToken, createUserDto.user2);
  });

  const createSharedAlbum = async (): Promise<{ id: string; assetId: string }> => {
    const asset = await utils.createAsset(owner.accessToken);
    const { id } = await utils.createAlbum(owner.accessToken, {
      albumName: 'Family photos',
      assetIds: [asset.id],
      albumUsers: [
        { userId: editor.userId, role: AlbumUserRole.Editor },
        { userId: viewer.userId, role: AlbumUserRole.Viewer },
      ],
    });
    return { id, assetId: asset.id };
  };

  test("an editor can add a photo and remove the owner's photo from the album", async ({ context, page }) => {
    const { id, assetId } = await createSharedAlbum();
    const addition = await utils.createAsset(editor.accessToken);
    await utils.setAuthCookies(context, editor.accessToken);
    await page.goto(`/albums/${id}`);
    await page.getByLabel('Add photos').click();
    await thumbnailUtils.withAssetId(page, addition.id).click();
    await page.getByRole('button', { name: 'Add assets' }).click();
    await expect(page.getByLabel('Add photos')).toBeVisible();
    await page.reload();
    await expect(thumbnailUtils.withAssetId(page, addition.id)).toBeVisible();
    await thumbnailUtils.withAssetId(page, assetId).hover();
    await thumbnailUtils.selectButton(page, assetId).click();
    await page.getByRole('button', { name: 'Menu', exact: true }).click();
    const remove = page.getByRole('menuitem', { name: 'Remove from album' });
    await expect(remove).toBeVisible();
    await remove.click();
    await page.getByRole('dialog').getByRole('button', { name: 'Confirm' }).click();
    await expect(thumbnailUtils.withAssetId(page, assetId)).toHaveCount(0);
    await expect(thumbnailUtils.withAssetId(page, addition.id)).toBeVisible();
  });

  for (const { spaceRole, albumRole, canRemove } of [
    { spaceRole: SharedSpaceRole.Editor, albumRole: AlbumUserRole.Viewer, canRemove: true },
    { spaceRole: SharedSpaceRole.Editor, albumRole: 'none', canRemove: true },
    { spaceRole: SharedSpaceRole.Viewer, albumRole: AlbumUserRole.Viewer, canRemove: false },
  ] as const) {
    for (const menu of ['photo', 'selection']) {
      test(`remove own photo via ${menu} menu (space ${spaceRole}, album ${albumRole})`, async ({ context, page }) => {
        const space = await utils.createSpace(owner.accessToken, { name: 'Family space' });
        const { userId, accessToken } = editor;
        await utils.addSpaceMember(owner.accessToken, space.id, { userId, role: SharedSpaceRole.Editor });
        const { id } = await utils.createAlbum(owner.accessToken, {
          albumName: 'Linked photos',
          albumUsers: albumRole === 'none' ? [] : [{ userId, role: albumRole }],
        });
        await utils.linkSpaceAlbum(owner.accessToken, space.id, id);
        const asset = await utils.createAsset(accessToken);
        const added = await addAssetsToAlbum(
          { id, bulkIdsDto: { ids: [asset.id] } },
          { headers: asBearerAuth(accessToken) },
        );
        expect(added).toMatchObject([{ id: asset.id, success: true }]);
        const auth = { headers: asBearerAuth(owner.accessToken) };
        if (spaceRole === SharedSpaceRole.Viewer) {
          await updateMember({ id: space.id, userId, sharedSpaceMemberUpdateDto: { role: spaceRole } }, auth);
        }

        await utils.setAuthCookies(context, accessToken);
        const [spaces] = await Promise.all([
          page.waitForResponse((response) => new URL(response.url()).pathname === '/api/shared-spaces'),
          page.goto(`/albums/${id}`),
        ]);
        expect(await spaces.json()).toContainEqual(
          expect.objectContaining({
            id: space.id,
            members: expect.arrayContaining([expect.objectContaining({ userId, role: spaceRole })]),
          }),
        );
        const thumbnail = thumbnailUtils.withAssetId(page, asset.id);
        if (menu === 'photo') {
          await thumbnail.click();
          await page.getByTestId('asset-viewer-navbar-actions').getByRole('button', { name: 'More' }).click();
        } else {
          await thumbnail.hover();
          await thumbnailUtils.selectButton(page, asset.id).click();
          await page.getByRole('button', { name: 'Menu', exact: true }).click();
        }

        const remove = page.getByRole('menuitem', { name: 'Remove from album' });
        if (canRemove) {
          await remove.click();
          if (menu === 'selection') {
            await page.getByRole('dialog').getByRole('button', { name: 'Confirm' }).click();
          }
          await expect.poll(() => getAlbumInfo({ id }, auth)).toMatchObject({ assetCount: 0 });
          await expect(page).toHaveURL((url) => url.pathname === `/albums/${id}`);
          await expect(thumbnail).toHaveCount(0);
        } else {
          await expect(page.getByRole('menuitem', { name: 'Download' })).toBeVisible();
          await expect(remove).toHaveCount(0);
          await expect(getAlbumInfo({ id }, auth)).resolves.toMatchObject({ assetCount: 1 });
        }
        const original = await utils.getAssetInfo(accessToken, asset.id);
        expect(original).toMatchObject({ id: asset.id, isTrashed: false });
      });
    }
  }

  for (const role of [AlbumUserRole.Owner, AlbumUserRole.Editor, AlbumUserRole.Viewer]) {
    test(`opens options as an album ${role}`, async ({ context, page }) => {
      const { id } = await createSharedAlbum();
      const user = { owner, editor, viewer }[role];
      await utils.setAuthCookies(context, user.accessToken);
      await page.goto(`/albums/${id}`);
      await page.getByLabel('Album options').click();
      await page.getByRole('menuitem', { name: 'Options', exact: true }).click();

      const dialog = page.getByRole('dialog');
      const order = dialog.getByRole('button', { name: 'Display order' });
      const activity = dialog.getByRole('switch', { name: 'Comments & likes' });
      const addUser = dialog.getByRole('button', { name: 'Add user' });
      const links = dialog.getByText('Shared links');
      const viewerRole = dialog.getByRole('button').filter({ hasText: 'Viewer' });
      await expect(order).toHaveText('Newest first');
      await expect(activity).toBeChecked();
      if (role === AlbumUserRole.Owner) {
        await expect(addUser).toBeVisible();
        await expect(links).toBeVisible();
        await expect(viewerRole).toBeEnabled();
      } else {
        await expect(addUser).toHaveCount(0);
        await expect(links).toHaveCount(0);
        await expect(viewerRole).toBeDisabled();
      }

      if (role === AlbumUserRole.Viewer) {
        await expect(order).toBeDisabled();
        await expect(activity).toBeDisabled();
        await expect(activity).toHaveAttribute('aria-readonly', 'true');
        return;
      }

      await expect(order).toBeEnabled();
      await order.click();
      await page.getByRole('option', { name: 'Oldest first' }).click();
      await activity.click();

      await expect
        .poll(() => getAlbumInfo({ id }, { headers: asBearerAuth(owner.accessToken) }))
        .toMatchObject({ order: AssetOrder.Asc, isActivityEnabled: false });
    });
  }
});
