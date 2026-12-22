import {
  bulkTagAssets,
  getAllTags,
  queryTagsForAssets,
  SharedSpaceRole,
  type LoginResponseDto,
  type TagResponseDto,
} from '@immich/sdk';
import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { createUserDto } from 'src/fixtures';
import { asBearerAuth, utils } from 'src/utils';

// Web E2E for tagging a photo you do not own, through the tag dialog and against the real server
// (specs/2026-12-12-tag-picker-own-tag-design.md and section 4.8 of
// specs/2026-08-14-space-editor-asset-permissions-design.md). Bob's photo sits in a space; a space Editor adds and
// removes tags on it, a space Viewer cannot.
//
// Bob's own tag sits on a second photo of his in the same space: that makes the tag visible to the other members, so the
// dialog offers it, without it being on the photo under test.
//
// Every test runs at desktop and at phone width and attaches the dialog's states to the report. Tag names carry the
// width, because a tag a user created in one test stays in that user's list for the next.

const VIEWPORTS = [
  { label: 'desktop', viewport: { width: 1280, height: 720 } },
  { label: 'phone', viewport: { width: 393, height: 852 } },
];

const dialogOf = (page: Page) => page.getByRole('dialog');
const pillsOf = (page: Page) => dialogOf(page).getByTestId('tag-pill-label');
const panelTagsOf = (page: Page) => page.getByTestId('detail-panel-tags');

const attachScreenshot = async (page: Page, name: string) => {
  const body = await page.screenshot({ animations: 'disabled' });
  await test.info().attach(name, { body, contentType: 'image/png' });
};

// Opens the photo inside the space by its address, not by a click on its tile: at phone width the open filter panel
// leaves tiles so small that a click in the middle selects the photo instead of opening it, and the opening animation
// would cover the first screenshots.
const openPhotoFromSpace = async (page: Page, spaceId: string, assetId: string) => {
  await page.goto(`/spaces/${spaceId}/photos/${assetId}`);
  await page.waitForSelector('#immich-asset-viewer');
  await expect(page).toHaveURL(`/spaces/${spaceId}/photos/${assetId}`);
};

const openInfoPanel = async (page: Page) => {
  await page.getByTestId('asset-viewer-navbar-actions').getByRole('button', { name: 'Info' }).click();
  await expect(panelTagsOf(page)).toBeVisible();
};

/** Opens the dialog with the Add tag button of the open info panel, or with the shortcut `t`. */
const openDialog = async (page: Page, via: 'button' | 'shortcut' = 'button') => {
  await (via === 'button'
    ? panelTagsOf(page).getByRole('button', { name: 'Add tag' }).click()
    : page.keyboard.press('t'));
  await expect(dialogOf(page).getByRole('button', { name: 'Save tags' })).toBeVisible();
  await expect(dialogOf(page).getByRole('alert')).toHaveCount(0);
};

/** Types `value` and picks the one option of that name: an existing tag, or the entry that creates it. */
const pickTag = async (page: Page, value: string) => {
  await dialogOf(page).getByRole('combobox').fill(value);
  const option = dialogOf(page).getByRole('option', { name: value, exact: true });
  await expect(option).toHaveCount(1);
  await attachScreenshot(page, `options for ${value}`);
  await option.click();
  await expect(pillsOf(page)).toHaveText([value]);
};

/** Removes the only tag in the dialog. */
const removeTag = async (page: Page, value: string) => {
  await expect(pillsOf(page)).toHaveText([value]);
  await dialogOf(page).getByTestId('tag-pill-remove-button').click();
  await expect(pillsOf(page)).toHaveCount(0);
};

const saveDialog = async (page: Page) => {
  await dialogOf(page).getByRole('button', { name: 'Save tags' }).click();
  await expect(dialogOf(page)).toHaveCount(0);
};

test.describe("Tag dialog on a space member's photo", () => {
  let admin: LoginResponseDto;
  let owner: LoginResponseDto;
  let editor: LoginResponseDto;
  let viewer: LoginResponseDto;
  let bob: LoginResponseDto;

  test.beforeAll(async () => {
    utils.initSdk();
    await utils.resetDatabase();
    admin = await utils.adminSetup();

    [owner, editor, viewer, bob] = await Promise.all([
      utils.userSetup(admin.accessToken, createUserDto.create('tdse-owner')),
      utils.userSetup(admin.accessToken, createUserDto.create('tdse-editor')),
      utils.userSetup(admin.accessToken, createUserDto.create('tdse-viewer')),
      utils.userSetup(admin.accessToken, createUserDto.create('tdse-bob')),
    ]);

    // Tags are off by default, and the web reads the preference once at page load.
    await Promise.all(
      [editor, viewer].map((actor) => utils.updateMyPreferences(actor.accessToken, { tags: { enabled: true } })),
    );
  });

  /** A fresh space with two photos of Bob: the one under test and, with `bobsTag`, one that carries Bob's tag. */
  const createFixture = async (name: string, bobsTag?: string) => {
    const space = await utils.createSpace(owner.accessToken, { name });
    await utils.addSpaceMember(owner.accessToken, space.id, { userId: editor.userId, role: SharedSpaceRole.Editor });
    await utils.addSpaceMember(owner.accessToken, space.id, { userId: viewer.userId, role: SharedSpaceRole.Viewer });
    // Adding his own photos to the space takes the Editor role.
    await utils.addSpaceMember(owner.accessToken, space.id, { userId: bob.userId, role: SharedSpaceRole.Editor });
    const { id: photoId } = await utils.createAsset(bob.accessToken);
    const { id: otherPhotoId } = await utils.createAsset(bob.accessToken);
    await utils.addSpaceAssets(bob.accessToken, space.id, [photoId, otherPhotoId]);
    // Metadata extraction rewrites the owner's tags on a photo, so it has to be done before Bob tags.
    await utils.waitForQueueFinish(admin.accessToken, 'metadataExtraction');

    if (bobsTag) {
      const [tag] = await utils.upsertTags(bob.accessToken, [bobsTag]);
      await utils.tagAssets(bob.accessToken, tag.id, [otherPhotoId]);
    }
    return { spaceId: space.id, photoId, otherPhotoId };
  };

  /** All tags on a photo, whoever owns them, read as the photo's owner. */
  const tagIdsOn = async (assetId: string) => {
    const links = await queryTagsForAssets(
      { tagsForAssetsDto: { assetIds: [assetId] } },
      { headers: asBearerAuth(bob.accessToken) },
    );
    return links.map(({ tagId }) => tagId);
  };

  /** The one tag of that value which `user` owns. */
  const ownTag = async (user: LoginResponseDto, value: string): Promise<TagResponseDto> => {
    const tags = await getAllTags({ headers: asBearerAuth(user.accessToken) });
    const own = tags.filter((tag) => tag.value === value && tag.ownerId === user.userId);
    expect(own).toHaveLength(1);
    return own[0];
  };

  const openAs = async (
    user: LoginResponseDto,
    context: BrowserContext,
    page: Page,
    { spaceId, photoId }: { spaceId: string; photoId: string },
  ) => {
    await utils.setAuthCookies(context, user.accessToken);
    await openPhotoFromSpace(page, spaceId, photoId);
  };

  for (const { label, viewport } of VIEWPORTS) {
    test.describe(label, () => {
      test.use({ viewport });

      test('an Editor puts a new tag on the photo and takes it off again', async ({ context, page }) => {
        const value = `Sunset ${label}`;
        const fixture = await createFixture(`TDSE new ${label}`);
        await openAs(editor, context, page, fixture);
        await openInfoPanel(page);

        await openDialog(page);
        await attachScreenshot(page, 'dialog without tags');
        await pickTag(page, value);
        await attachScreenshot(page, 'dialog with the new tag');
        await saveDialog(page);

        await expect(panelTagsOf(page).getByText(value, { exact: true })).toBeVisible();
        await attachScreenshot(page, 'detail panel with the new tag');
        const tag = await ownTag(editor, value);
        expect(await tagIdsOn(fixture.photoId)).toEqual([tag.id]);

        await openDialog(page);
        await removeTag(page, value);
        await attachScreenshot(page, 'dialog after removing the tag');
        await saveDialog(page);

        await expect(panelTagsOf(page).getByText(value, { exact: true })).toHaveCount(0);
        expect(await tagIdsOn(fixture.photoId)).toEqual([]);
      });

      test("an Editor who picks another member's tag puts their own tag of that name on the photo and takes it off again", async ({
        context,
        page,
      }) => {
        const value = `Wedding ${label}`;
        const fixture = await createFixture(`TDSE existing ${label}`, value);
        const { id: bobsTagId } = await ownTag(bob, value);
        const expectBobsTagUntouched = async () => {
          expect(await ownTag(bob, value)).toMatchObject({ id: bobsTagId, value, ownerId: bob.userId });
          expect(await tagIdsOn(fixture.otherPhotoId)).toEqual([bobsTagId]);
        };
        await openAs(editor, context, page, fixture);
        await openInfoPanel(page);

        await openDialog(page);
        await pickTag(page, value);
        await saveDialog(page);

        await expect(panelTagsOf(page).getByText(value, { exact: true })).toBeVisible();
        const editorsTag = await ownTag(editor, value);
        expect(editorsTag.id).not.toBe(bobsTagId);
        expect(await tagIdsOn(fixture.photoId)).toEqual([editorsTag.id]);
        await expectBobsTagUntouched();

        await openDialog(page);
        await removeTag(page, value);
        await saveDialog(page);

        await expect(panelTagsOf(page).getByText(value, { exact: true })).toHaveCount(0);
        expect(await tagIdsOn(fixture.photoId)).toEqual([]);
        await expectBobsTagUntouched();
      });

      test('a tag that an Editor removes and picks again in one go stays on the photo', async ({ context, page }) => {
        const value = `Holiday ${label}`;
        // Bob holds a tag of the same name, so the name stands for two tags the Editor can see.
        const fixture = await createFixture(`TDSE again ${label}`, value);
        const [editorsTag] = await utils.upsertTags(editor.accessToken, [value]);
        await bulkTagAssets(
          { tagBulkAssetsDto: { assetIds: [fixture.photoId], tagIds: [editorsTag.id] } },
          { headers: asBearerAuth(editor.accessToken) },
        );
        expect(await tagIdsOn(fixture.photoId)).toEqual([editorsTag.id]);
        await openAs(editor, context, page, fixture);
        await openInfoPanel(page);

        await openDialog(page, 'shortcut');
        await removeTag(page, value);
        await pickTag(page, value);
        await attachScreenshot(page, 'dialog after picking the tag again');
        await saveDialog(page);

        await expect(panelTagsOf(page).getByText(value, { exact: true })).toBeVisible();
        expect(await tagIdsOn(fixture.photoId)).toEqual([editorsTag.id]);
      });

      test('a Viewer sees the tags, gets no way to change them, and the server refuses', async ({ context, page }) => {
        const value = `Family ${label}`;
        const fixture = await createFixture(`TDSE viewer ${label}`, value);
        const bobsTag = await ownTag(bob, value);
        await utils.tagAssets(bob.accessToken, bobsTag.id, [fixture.photoId]);
        await openAs(viewer, context, page, fixture);

        // The shortcut first, then `i`: the panel it opens shows that the page was handling keys.
        await page.keyboard.press('t');
        await page.keyboard.press('i');
        await expect(panelTagsOf(page).getByText(value, { exact: true })).toBeVisible();
        await expect(dialogOf(page)).toHaveCount(0);
        await expect(panelTagsOf(page).getByRole('button', { name: 'Add tag' })).toHaveCount(0);
        await expect(panelTagsOf(page).getByRole('button', { name: 'Remove tag' })).toHaveCount(0);
        await attachScreenshot(page, 'detail panel of a Viewer');

        const headers = asBearerAuth(viewer.accessToken);
        const assetIds = [fixture.photoId];
        await expect(queryTagsForAssets({ tagsForAssetsDto: { assetIds } }, { headers })).rejects.toMatchObject({
          status: 400,
        });
        const [viewersTag] = await utils.upsertTags(viewer.accessToken, [`Viewer ${label}`]);
        const response = await bulkTagAssets({ tagBulkAssetsDto: { assetIds, tagIds: [viewersTag.id] } }, { headers });
        expect(response).toMatchObject({ count: 0, taggedAssetIds: [], skippedAssetIds: assetIds });
        expect(await tagIdsOn(fixture.photoId)).toEqual([bobsTag.id]);
      });
    });
  }
});
