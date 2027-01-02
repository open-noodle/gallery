import PlanCard from '#lib/gallery/storage-migration/PlanCard.svelte';
import { GiB, stored, useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { getDefaultPlan, noFiles } from '#lib/gallery/storage-migration/storage-migration.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import { StorageMigrationDirection } from '@immich/sdk';
import type { ComponentProps } from 'svelte';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';

const own = stored({ originals: 1000, sidecars: 20, thumbnails: 3000 }, 50 * GiB);
const external = stored({ originals: 400, sidecars: 5 }, 10 * GiB);

const renderCard = async (props: Partial<ComponentProps<typeof PlanCard>> = {}) => {
  const plan = $state(getDefaultPlan());
  const onStart = vi.fn();
  await renderWithTooltips(PlanCard, {
    direction: StorageMigrationDirection.ToS3,
    own,
    external,
    plan,
    onStart,
    ...props,
  });
  return { plan, onStart };
};

const startButton = () => page.getByRole('button', { name: /^start migration$/i });
const externalSwitch = () => page.getByRole('switch', { name: 'Include external libraries' });
const fileType = (name: string) => page.getByRole('checkbox', { name, exact: true });
const parallel = () => page.getByRole('spinbutton', { name: 'Files moved at the same time' });

describe('PlanCard', () => {
  useEnglish();

  it('copies every file and deletes nothing, unless something else is chosen', async () => {
    const { onStart } = await renderCard();

    await expect.element(page.getByText('All file types, 4,020 files.')).toBeVisible();
    await expect.element(page.getByText(/Originals take 50 GiB/)).toBeVisible();
    await expect.element(page.getByText('4,020 files will be copied to S3. Nothing is deleted.')).toBeVisible();

    await startButton().click();
    expect(onStart).toHaveBeenCalledOnce();
  });

  it('counts only the chosen file types', async () => {
    const { plan } = await renderCard();
    await page.getByRole('button', { name: 'Choose file types' }).click();

    await fileType('Thumbnails').click();
    await expect.element(page.getByText('7 of 8 file types, 1,020 files.')).toBeVisible();
    expect(plan.fileTypes.thumbnails).toBe(false);

    await fileType('Originals').click();
    await expect.element(page.getByText(/^20 files will be copied to S3/)).toBeVisible();
    await expect.element(page.getByText(/Originals take/)).not.toBeInTheDocument();
  });

  it('cannot start when no chosen type has a file', async () => {
    await renderCard({ own: stored({ thumbnails: 3000 }), external: noFiles });
    await page.getByRole('button', { name: 'Choose file types' }).click();

    await fileType('Thumbnails').click();

    await expect.element(startButton()).toBeDisabled();
    await expect.element(page.getByText('Choose a file type that has files to move.')).toBeVisible();
  });

  it('leaves external libraries alone until they are included', async () => {
    const { plan } = await renderCard();
    await expect.element(page.getByText(/^405 more files \(10 GiB of originals\)/)).toBeVisible();

    await externalSwitch().click();

    expect(plan.includeExternalLibraries).toBe(true);
    await expect.element(page.getByText('All file types, 4,425 files.')).toBeVisible();
    await expect.element(page.getByText(/Originals take 60 GiB/)).toBeVisible();
    await expect.element(page.getByText(/^405 files \(10 GiB of originals\) in your own folders move/)).toBeVisible();
  });

  it('has nothing to say about external libraries when none of their files can move', async () => {
    await renderCard();
    await page.getByRole('button', { name: 'Choose file types' }).click();

    await fileType('Originals').click();
    await expect.element(page.getByText(/^5 more files \(0 B of originals\)/)).toBeVisible();

    await fileType('Sidecars').click();
    await expect.element(externalSwitch()).not.toBeInTheDocument();
  });

  it('warns before it deletes from the folders of external libraries', async () => {
    const { plan } = await renderCard();

    await page.getByRole('radio', { name: 'Delete it from disk' }).click();
    expect(plan.deleteSource).toBe(true);
    await expect.element(page.getByText('4,020 files will be moved to S3 and deleted from disk.')).toBeVisible();
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();

    await externalSwitch().click();
    await expect.element(page.getByRole('alert')).toMatchTextContent('This deletes files from your own folders');
    await expect
      .element(page.getByText(/^4,425 files will be moved to S3 and deleted from disk, 405 of them/))
      .toBeVisible();

    await page.getByRole('radio', { name: 'Keep the copy on disk' }).click();
    expect(plan.deleteSource).toBe(false);
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
  });

  it('offers only external libraries once everything else has moved', async () => {
    await renderCard({ own: noFiles });
    await expect.element(page.getByText(/^405 files \(10 GiB of originals\) are in your own folders/)).toBeVisible();
    await expect.element(startButton()).not.toBeInTheDocument();

    await externalSwitch().click();
    await expect.element(page.getByText(/^405 files will be copied to S3/)).toBeVisible();
    await expect.element(startButton()).toBeEnabled();
    await expect.element(externalSwitch()).toHaveFocus();

    await externalSwitch().click();
    await expect.element(startButton()).not.toBeInTheDocument();
    await expect.element(externalSwitch()).toHaveFocus();
  });

  it('takes the files of external libraries along on the way to disk', async () => {
    const { plan } = await renderCard({ direction: StorageMigrationDirection.ToDisk, external: undefined });

    await expect.element(page.getByText('External library files go back to their own folders')).toBeVisible();
    await expect.element(externalSwitch()).not.toBeInTheDocument();
    await expect
      .element(page.getByText('4,020 files will be copied to disk. Nothing is deleted from S3.'))
      .toBeVisible();

    await page.getByRole('radio', { name: 'Delete it from S3' }).click();
    expect(plan.deleteSource).toBe(true);
    await expect.element(page.getByText('4,020 files will be moved to disk and deleted from S3.')).toBeVisible();
  });

  it('keeps the number of parallel files in what the server accepts', async () => {
    const { plan } = await renderCard();

    await page.getByRole('button', { name: 'One more' }).click();
    expect(plan.concurrency).toBe(6);

    const enter = async (value: string) => {
      await userEvent.fill(parallel(), value);
      await userEvent.tab();
    };
    await enter('99');
    await expect.element(parallel()).toHaveValue(20);
    expect(plan.concurrency).toBe(20);
    await expect.element(page.getByRole('button', { name: 'One more' })).toBeDisabled();

    await enter('0');
    await expect.element(parallel()).toHaveValue(1);
    expect(plan.concurrency).toBe(1);
    await expect.element(page.getByRole('button', { name: 'One fewer' })).toBeDisabled();

    await enter('');
    await expect.element(parallel()).toHaveValue(1);
    expect(plan.concurrency).toBe(1);
  });

  it.each([{ starting: true }, { disabled: true }])('cannot start with %o', async (props) => {
    await renderCard(props);

    await expect.element(startButton()).toBeDisabled();
  });
});
