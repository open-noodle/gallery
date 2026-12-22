import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import type { TagResponseDto, TagsForAssetsResponseDto } from '@immich/sdk';
import { tick } from 'svelte';
import { expect, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import AssetTagModal from './AssetTagModal.svelte';

// Fork test of the upstream dialog (specs/2026-12-12-tag-picker-own-tag-design.md): each value is listed once, and a
// picked tag another user owns is resolved into the caller's own namespace before tagging.
const me = factory.user({ id: 'me' });
const tag = (id: string, value: string, ownerId: string) => factory.tag({ id, value, name: value, ownerId });

const options = () => page.getByRole('option');
const combobox = () => page.getByRole('combobox');
const save = () => page.getByRole('button', { name: 'save_tags' });
const saveChanges = async () => {
  (save().element() as HTMLElement).focus();
  await tick();
  await save().click();
};

const setup = async (
  api: Mock['api'],
  settle: Mock['settle'],
  allTags: TagResponseDto[],
  {
    assetIds = ['asset-1'],
    assignments = [],
  }: { assetIds?: string[]; assignments?: TagsForAssetsResponseDto[] | 'refused' } = {},
) => {
  authManager.setUser(me);
  authManager.setPreferences(factory.preferences());
  api.on({
    getAllTags: () => ({ json: allTags }),
    queryTagsForAssets: () =>
      assignments === 'refused'
        ? { status: 400, json: { message: 'Not found or no asset.update access', statusCode: 400 } }
        : { json: assignments },
  });
  const onClose = vi.fn();
  await render(AssetTagModal, { assetIds, onClose });
  await settle();
  await expect.element(combobox()).toBeEnabled();
  await combobox().click();
  return onClose;
};

test('lists a value that several users hold once', async ({ api, settle }) => {
  await setup(api, settle, [
    tag('own-wedding', 'Wedding', me.id),
    tag('foreign-wedding', 'Wedding', 'other'),
    tag('own-holiday', 'Holiday', me.id),
  ]);

  expect(page.getByRole('option', { name: 'Wedding' }).elements()).toHaveLength(1);
  expect(page.getByRole('option', { name: 'Holiday' }).elements()).toHaveLength(1);
});

test("tags with the caller's own tag when another user's tag is picked", async ({ api, settle }) => {
  const onClose = await setup(api, settle, [tag('foreign-wedding', 'Wedding', 'other')]);
  api.on({ upsertTags: () => ({ json: [tag('own-wedding', 'Wedding', me.id)] }) });

  await options().first().click();
  await saveChanges();
  await settle();

  expect(api.upsertTags).toHaveBeenCalledWith({ body: { tags: ['Wedding'] } });
  expect(api.bulkTagAssets).toHaveBeenCalledWith({ body: { assetIds: ['asset-1'], tagIds: ['own-wedding'] } });
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledExactlyOnceWith(true));
});

test("tags with the picked id and no upsert when the caller's own tag is picked", async ({ api, settle }) => {
  const onClose = await setup(api, settle, [tag('own-holiday', 'Holiday', me.id)]);

  await options().first().click();
  await saveChanges();
  await settle();

  expect(api.upsertTags).not.toHaveBeenCalled();
  expect(api.bulkTagAssets).toHaveBeenCalledWith({ body: { assetIds: ['asset-1'], tagIds: ['own-holiday'] } });
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledExactlyOnceWith(true));
});

test('tags nothing and keeps the dialog open when resolving the picked tags fails', async ({ api, settle, logger }) => {
  const onClose = await setup(api, settle, [tag('foreign-wedding', 'Wedding', 'other')]);
  api.on({ upsertTags: () => ({ status: 500, json: { message: 'Failed', statusCode: 500 } }) });

  await options().first().click();
  await saveChanges();
  await settle();

  expect(api.upsertTags).toHaveBeenCalled();
  expect(api.bulkTagAssets).not.toHaveBeenCalled();
  expect(onClose).not.toHaveBeenCalled();
  expect(logger.error).toHaveBeenCalled();
});

// Upstream's dialog also removes tags, and its save tags first and untags second. So an own tag that ends up in both
// lists is lost.
const wedding = {
  own: tag('own-wedding', 'Wedding', me.id),
  // Listed first: GET /tags orders by value only, so equal values come in any order.
  foreign: tag('foreign-wedding', 'Wedding', 'other'),
};
const pills = () => page.getByTestId('tag-pill-label');
const removeButtons = () => page.getByTestId('tag-pill-remove-button');
// Focus first, as in saveChanges: leaving the input closes the option list, which moves the pills under the pointer.
const removeFirstTag = async () => {
  (removeButtons().first().element() as HTMLElement).focus();
  await tick();
  await removeButtons().first().click();
};
const pickWedding = async () => {
  await combobox().fill('Wedding');
  await page.getByRole('option', { name: 'Wedding' }).click();
};

/** Answers upsert, tag and untag like the server does for a caller who may edit every asset; returns the links. */
const serveLinks = (api: Mock['api'], tagIds: string[]) => {
  const links = new Set(tagIds);
  api.on({
    upsertTags: ({ body }) => ({
      json: body.tags.map((value: string) => tag(`own-${value.toLowerCase()}`, value, me.id)),
    }),
    bulkTagAssets: ({ body }) => {
      for (const id of body.tagIds) {
        links.add(id);
      }
      return { json: { count: 1, taggedAssetIds: body.assetIds, skippedAssetIds: [], skippedTagIds: [] } };
    },
    bulkUntagAssets: ({ body }) => {
      for (const id of body.tagIds) {
        links.delete(id);
      }
      return { json: { count: 1 } };
    },
  });
  return links;
};

test('keeps your own tag when you remove it and pick the same name again', async ({ api, settle }) => {
  const onClose = await setup(api, settle, [wedding.foreign, wedding.own], {
    assignments: [{ tagId: wedding.own.id, assetIds: ['asset-1'] }],
  });
  const links = serveLinks(api, [wedding.own.id]);

  await removeFirstTag();
  await expect.poll(() => pills().elements().length).toBe(0);
  await pickWedding();
  await expect.element(pills()).toHaveTextContent('Wedding');
  await saveChanges();
  await settle();

  expect([...links]).toEqual([wedding.own.id]);
  expect(api.bulkUntagAssets).not.toHaveBeenCalled();
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledOnce());
});

test("keeps your own tag when you pick another member's tag of that name and then remove yours", async ({
  api,
  settle,
}) => {
  const onClose = await setup(api, settle, [wedding.foreign, wedding.own], {
    assignments: [{ tagId: wedding.own.id, assetIds: ['asset-1'] }],
  });
  const links = serveLinks(api, [wedding.own.id]);

  await pickWedding();
  await expect.poll(() => pills().elements().length).toBe(2);
  await removeFirstTag();
  await expect.element(pills()).toHaveTextContent('Wedding');
  await saveChanges();
  await settle();

  expect(api.upsertTags).toHaveBeenCalledWith({ body: { tags: ['Wedding'] } });
  expect(api.bulkTagAssets).toHaveBeenCalledWith({ body: { assetIds: ['asset-1'], tagIds: [wedding.own.id] } });
  expect([...links]).toEqual([wedding.own.id]);
  expect(api.bulkUntagAssets).not.toHaveBeenCalled();
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledExactlyOnceWith(true));
});

// Whose tags the dialog removes: only the caller's own, as the detail panel's `removableTagIds`.
test("removes your own tag from a member's photo and offers no remove button on the owner's tag", async ({
  api,
  settle,
}) => {
  const ownersTag = tag('owners-holiday', 'Holiday', 'other');
  const onClose = await setup(api, settle, [ownersTag, wedding.own], {
    assignments: [
      { tagId: ownersTag.id, assetIds: ['asset-1'] },
      { tagId: wedding.own.id, assetIds: ['asset-1'] },
    ],
  });
  const links = serveLinks(api, [ownersTag.id, wedding.own.id]);

  await expect.poll(() => pills().elements().length).toBe(2);
  expect(removeButtons().elements()).toHaveLength(1);
  await removeFirstTag();
  await expect.element(pills()).toHaveTextContent('Holiday');
  await saveChanges();
  await settle();

  expect(api.bulkUntagAssets).toHaveBeenCalledWith({ body: { assetIds: ['asset-1'], tagIds: [wedding.own.id] } });
  expect(api.bulkTagAssets).not.toHaveBeenCalled();
  expect([...links]).toEqual([ownersTag.id]);
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledExactlyOnceWith(true));
});

test('takes back a picked tag of another member without untagging it where it already was', async ({ api, settle }) => {
  const onClose = await setup(api, settle, [wedding.foreign], {
    assetIds: ['asset-1', 'asset-2'],
    assignments: [{ tagId: wedding.foreign.id, assetIds: ['asset-1'] }],
  });

  await expect.element(pills()).toHaveClass('bg-gray-500');
  expect(removeButtons().elements()).toHaveLength(0);
  await pickWedding();
  await expect.element(pills()).toHaveClass('bg-primary');
  await removeFirstTag();
  await expect.element(pills()).toHaveClass('bg-gray-500');
  await saveChanges();
  await settle();

  expect(api.bulkTagAssets).not.toHaveBeenCalled();
  expect(api.bulkUntagAssets).not.toHaveBeenCalled();
  expect(onClose).toHaveBeenCalledExactlyOnceWith(false);
});

test("tags your own and a member's photo in one selection with your own tag", async ({ api, settle }) => {
  const assetIds = ['my-asset', 'member-asset'];
  const onClose = await setup(api, settle, [wedding.foreign, wedding.own], {
    assetIds,
    assignments: [
      { tagId: wedding.foreign.id, assetIds: ['member-asset'] },
      { tagId: wedding.own.id, assetIds: ['my-asset'] },
    ],
  });
  serveLinks(api, []);

  await pickWedding();
  await saveChanges();
  await settle();

  expect(api.upsertTags).not.toHaveBeenCalled();
  expect(api.bulkTagAssets).toHaveBeenCalledWith({ body: { assetIds, tagIds: [wedding.own.id] } });
  expect(api.bulkUntagAssets).not.toHaveBeenCalled();
  await vi.waitFor(() => expect(onClose).toHaveBeenCalledExactlyOnceWith(true));
});

test('shows the error and saves nothing when the server refuses the assignments', async ({ api, settle }) => {
  const onClose = await setup(api, settle, [wedding.foreign, wedding.own], { assignments: 'refused' });

  await expect.element(page.getByRole('alert')).toHaveTextContent('errors.failed_to_tag_assets');
  await pickWedding();
  await expect.element(pills()).toHaveTextContent('Wedding');
  await expect.element(save()).toBeDisabled();
  document.querySelector('form')?.requestSubmit();
  await settle();

  expect(api.upsertTags).not.toHaveBeenCalled();
  expect(api.bulkTagAssets).not.toHaveBeenCalled();
  expect(onClose).not.toHaveBeenCalled();
});
