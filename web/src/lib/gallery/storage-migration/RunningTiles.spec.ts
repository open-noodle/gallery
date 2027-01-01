import RunningTiles from '#lib/gallery/storage-migration/RunningTiles.svelte';
import { useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

describe('RunningTiles', () => {
  useEnglish();

  it('shows how many files are left, and no number while it is not known', async () => {
    const { rerender } = await render(RunningTiles, {});
    const tiles = page.getByRole('region', { name: 'Status' });
    expect(tiles.element().textContent.match(/…/g)).toHaveLength(2);

    await rerender({ toGo: 89_317, copying: 1 });

    await expect.element(tiles).toMatchTextContent('Still to go Running 89,317 files');
    await expect.element(tiles).toMatchTextContent('Being copied now 1 file ');
  });
});
