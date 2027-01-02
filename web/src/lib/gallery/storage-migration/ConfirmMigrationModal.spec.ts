import ConfirmMigrationModal from '#lib/gallery/storage-migration/ConfirmMigrationModal.svelte';
import { stored, useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { getDefaultPlan, type FileType, type MigrationPlan } from '#lib/gallery/storage-migration/storage-migration.ts';
import { StorageMigrationDirection } from '@immich/sdk';
import type { ComponentProps } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const own = stored({ originals: 1000, sidecars: 20, thumbnails: 3000 });
const external = stored({ originals: 400, sidecars: 5 });

const renderModal = async (
  plan: Partial<MigrationPlan> = {},
  props: Partial<ComponentProps<typeof ConfirmMigrationModal>> = {},
) => {
  const onClose = vi.fn();
  await render(ConfirmMigrationModal, {
    direction: StorageMigrationDirection.ToS3,
    own,
    plan: { ...getDefaultPlan(), deleteSource: true, ...plan },
    onClose,
    ...props,
  });
  return { onClose };
};

/** What the dialog says behind each label. */
const rows = () => {
  const list = page.getByRole('dialog').element().querySelector('dl')!;
  const terms = [...list.querySelectorAll('dt')].map((term) => term.textContent);
  const values = [...list.querySelectorAll('dd')].map((value) => value.textContent);
  return Object.fromEntries(terms.map((term, index) => [term.toLowerCase(), values[index]]));
};

const only = (...types: FileType[]) =>
  Object.fromEntries(
    Object.keys(getDefaultPlan().fileTypes).map((type) => [type, types.includes(type as FileType)]),
  ) as Record<FileType, boolean>;

describe('ConfirmMigrationModal', () => {
  useEnglish();

  it('sums up what is about to happen', async () => {
    await renderModal();

    await expect.element(page.getByText('This migration cannot be rolled back')).toBeVisible();
    expect(rows()).toEqual({
      move: '4,020 files from disk to S3',
      'file types': 'All',
      'after copying': 'Delete each file from disk',
      'at the same time': '5 files',
    });
  });

  it('names the file types that stay, or those that move where that is shorter', async () => {
    await renderModal({ fileTypes: { ...getDefaultPlan().fileTypes, thumbnails: false, previews: false } });
    expect(rows()).toMatchObject({
      move: '1,020 files from disk to S3',
      'file types': 'All except Thumbnails and Previews',
    });
  });

  it('lists a few file types by their names', async () => {
    await renderModal({ fileTypes: only('originals', 'sidecars') });
    expect(rows()).toMatchObject({ 'file types': 'Originals and Sidecars' });
  });

  it('says that files are deleted from the folders of external libraries', async () => {
    await renderModal({ includeExternalLibraries: true }, { external });

    expect(rows()).toMatchObject({
      move: '4,425 files from disk to S3',
      'external libraries': 'Included, 405 files',
    });
    await expect.element(page.getByText(/including from your external library folders/)).toBeVisible();
  });

  it('says that external libraries are left out', async () => {
    await renderModal({}, { external });

    expect(rows()).toMatchObject({ 'external libraries': 'Not included, their files stay where they are' });
    await expect.element(page.getByText(/including from your external library folders/)).not.toBeInTheDocument();
  });

  it('speaks of the other direction on the way to disk', async () => {
    await renderModal({}, { direction: StorageMigrationDirection.ToDisk });

    expect(rows()).toMatchObject({
      move: '4,020 files from S3 to disk',
      'after copying': 'Delete each file from S3',
    });
    await expect.element(page.getByText(/^Each file is deleted from S3 as soon as it is on disk/)).toBeVisible();
    await expect.element(page.getByRole('button', { name: 'Move and delete from S3' })).toBeVisible();
  });

  it('answers with the button that was pressed', async () => {
    const { onClose } = await renderModal();

    await page.getByRole('button', { name: 'Move and delete from disk' }).click();
    expect(onClose).toHaveBeenLastCalledWith(true);

    await page.getByRole('button', { name: 'Cancel' }).click();
    expect(onClose).toHaveBeenLastCalledWith(false);
  });
});
