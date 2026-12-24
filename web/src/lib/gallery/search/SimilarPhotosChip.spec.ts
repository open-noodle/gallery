import { getAssetMediaUrl } from '#lib/utils.ts';
import { navigate } from '#lib/utils/navigation.ts';
import { AssetMediaSize } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SimilarPhotosChip from './SimilarPhotosChip.svelte';

const pixel = 'data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7';
const assetId = '11111111-1111-4111-8111-111111111111';

vi.mock('#lib/utils.ts', { spy: true });
vi.mock('#lib/utils/navigation.ts', { spy: true });

describe('SimilarPhotosChip', () => {
  const source = page.getByRole('button', { name: 'similar_photos_open_source' });

  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(getAssetMediaUrl).mockReturnValue(pixel);
    vi.mocked(navigate).mockResolvedValue();
  });

  it('shows the label and the photo, never the asset id', async () => {
    await render(SimilarPhotosChip, { assetId, onRemove: vi.fn() });

    await expect.element(page.getByText('similar_photos', { exact: true })).toBeVisible();
    await expect.element(source).toBeVisible();
    expect(getAssetMediaUrl).toHaveBeenCalledWith({ id: assetId, size: AssetMediaSize.Thumbnail });
    expect(page.getByTestId('similar-photos-chip').element().textContent).not.toContain(assetId);
  });

  it('opens the source photo on this page, by mouse and by keyboard', async () => {
    await render(SimilarPhotosChip, { assetId, onRemove: vi.fn() });

    await source.click();
    await userEvent.keyboard('{Enter}');

    expect(navigate).toHaveBeenCalledTimes(2);
    expect(navigate).toHaveBeenCalledWith({ targetRoute: 'current', assetId });
  });

  it('keeps the label and the close button alone when the thumbnail fails, and retries for another photo', async () => {
    vi.mocked(getAssetMediaUrl).mockReturnValue('data:image/gif;base64,broken');
    const { rerender } = await render(SimilarPhotosChip, { assetId, onRemove: vi.fn() });

    await expect.element(source).not.toBeInTheDocument();
    const chip = page.getByTestId('similar-photos-chip');
    expect(chip.element().textContent.trim()).toBe('similar_photos');

    vi.mocked(getAssetMediaUrl).mockReturnValue(pixel);
    await rerender({ assetId: '22222222-2222-4222-8222-222222222222' });
    await expect.element(source).toBeVisible();
  });

  it('removes the similar search', async () => {
    const onRemove = vi.fn();
    await render(SimilarPhotosChip, { assetId, onRemove });

    await page.getByRole('button', { name: 'search_mode_remove_similar' }).click();

    expect(onRemove).toHaveBeenCalledOnce();
  });
});
