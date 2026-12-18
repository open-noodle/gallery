import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import type { TagResponseDto } from '@immich/sdk';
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

const setup = async (api: Mock['api'], settle: Mock['settle'], allTags: TagResponseDto[]) => {
  authManager.setUser(me);
  authManager.setPreferences(factory.preferences());
  api.on({ getAllTags: () => ({ json: allTags }), queryTagsForAssets: () => ({ json: [] }) });
  const onClose = vi.fn();
  await render(AssetTagModal, { assetIds: ['asset-1'], onClose });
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
