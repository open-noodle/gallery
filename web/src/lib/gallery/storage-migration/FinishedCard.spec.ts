import FinishedCard from '#lib/gallery/storage-migration/FinishedCard.svelte';
import { useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import { expect } from 'vitest';
import { page } from 'vitest/browser';

const batchId = '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4';

describe('FinishedCard', () => {
  useEnglish();

  it('shows a batch ID that can be copied', async () => {
    const writeText = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue();
    await renderWithTooltips(FinishedCard, { text: 'All done.', batchId });
    await expect.element(page.getByRole('status')).toHaveTextContent('Finished All done.');
    await expect.element(page.getByText(batchId)).toBeVisible();

    await page.getByRole('button', { name: 'Copy the batch ID' }).click();

    expect(writeText).toHaveBeenCalledExactlyOnceWith(batchId);
  });

  it('leaves the batch ID out of a migration that cannot be rolled back', async () => {
    await renderWithTooltips(FinishedCard, { text: 'All done.' });

    await expect.element(page.getByText('Batch ID')).not.toBeInTheDocument();
  });

  it('points to the server log for jobs that stopped', async () => {
    await renderWithTooltips(FinishedCard, { text: 'All done.', failedJobs: 2 });

    await expect.element(page.getByRole('status')).toMatchTextContent('2 jobs stopped with an error');
  });
});
