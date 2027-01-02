import Thumbnail from '#lib/components/assets/thumbnail/Thumbnail.svelte';
import GalleryViewer from '#lib/components/shared-components/gallery-viewer/GalleryViewer.svelte';
import { showDescriptionBadges } from '#lib/gallery/stores/preferences.store.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import { factory } from '#test/unit/factories.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import { setPage } from '#test/unit/mocks/app-state.svelte.ts';
import { AssetVisibility } from '@immich/sdk';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import '../../../app.css'; // some tests measure where things are drawn
import DescriptionBadge from './DescriptionBadge.svelte';

const described = (overrides: Partial<TimelineAsset> = {}) =>
  factory.timelineAsset({ hasDescription: true, isFavorite: false, ...overrides });

const badge = (container: HTMLElement) => container.querySelector('[data-description-badge]');

beforeEach(() => {
  showDescriptionBadges.set(true);
  setPage({ route: { id: '/(user)/photos/[[assetId=id]]' } });
});

describe('DescriptionBadge', () => {
  it('marks an asset with a description, out of the way of clicks and screen readers', async () => {
    const { container } = await render(DescriptionBadge, { asset: described() });

    expect(badge(container)?.querySelector('svg')).not.toBeNull();
    expect(badge(container)?.getAttribute('aria-hidden')).toBe('true');
    expect(badge(container)?.classList).toContain('pointer-events-none');
  });

  it('shows nothing without a description, or when the server does not say', async () => {
    for (const hasDescription of [false, undefined]) {
      const { container } = await render(DescriptionBadge, { asset: described({ hasDescription }) });
      expect(badge(container), String(hasDescription)).toBeNull();
    }
  });

  it('shows nothing once the user turned description icons off', async () => {
    showDescriptionBadges.set(false);
    const { container } = await render(DescriptionBadge, { asset: described() });

    expect(badge(container)).toBeNull();
  });

  it('sits above the heart and the archive icon when the thumbnail draws them', async () => {
    const archived = { visibility: AssetVisibility.Archive };
    const cases = [
      { asset: described(), showArchiveIcon: true, slot: 'bottom-2' },
      { asset: described({ isFavorite: true }), showArchiveIcon: true, slot: 'bottom-10' },
      { asset: described(archived), showArchiveIcon: true, slot: 'bottom-10' },
      { asset: described(archived), showArchiveIcon: false, slot: 'bottom-2' },
      { asset: described({ ...archived, isFavorite: true }), showArchiveIcon: true, slot: 'bottom-18' },
    ];
    for (const { slot, ...props } of cases) {
      const { container } = await render(DescriptionBadge, props);
      expect(badge(container)?.classList).toContain(slot);
    }
  });

  it('shows on a shared link, in the corner, where neither of those icons is drawn', async () => {
    setPage({ route: { id: '/(user)/share/[key]/[[photos=photos]]/[[assetId=id]]' } });
    const { container } = await render(DescriptionBadge, { asset: described({ isFavorite: true }) });

    expect(badge(container)?.classList).toContain('bottom-2');
  });
});

describe('DescriptionBadge on a thumbnail', () => {
  it('stays while the photo is selected, as the heart does', async () => {
    const { container } = await renderWithTooltips(Thumbnail, {
      asset: described({ isFavorite: true }),
      selected: true,
    });

    await expect.element(page.getByTestId('favorite-icon')).toBeInTheDocument();
    expect(badge(container)).not.toBeNull();
  });

  it('covers neither the heart nor the archive icon', async () => {
    const { container } = await renderWithTooltips(Thumbnail, {
      asset: described({ isFavorite: true, visibility: AssetVisibility.Archive }),
      showArchiveIcon: true,
    });

    await expect.element(page.getByTestId('archive-icon')).toBeInTheDocument();
    const { bottom } = badge(container)!.getBoundingClientRect();
    for (const mark of [page.getByTestId('favorite-icon'), page.getByTestId('archive-icon')]) {
      expect(bottom).toBeLessThanOrEqual(mark.element().getBoundingClientRect().top);
    }
  });

  it('is left out of thumbnails without selection, such as the stack strip', async () => {
    const { container } = await renderWithTooltips(Thumbnail, { asset: described(), readonly: true });

    expect(badge(container)).toBeNull();
  });
});

describe('DescriptionBadge in a list grid (search, folders, a link to chosen photos)', () => {
  it('follows a description written and cleared in the viewer', async () => {
    const { id } = factory.asset();
    const withDescription = (description: string) => factory.asset({ id, exifInfo: { description } });
    const { container } = await renderWithTooltips(GalleryViewer, {
      assets: [withDescription('')],
      assetInteraction: assetMultiSelectManager,
      viewport: { width: 900, height: 700 },
    });
    await expect.poll(() => container.querySelector('[data-asset]')).not.toBeNull();
    expect(badge(container)).toBeNull();

    eventManager.emit('AssetUpdate', withDescription('Lunch by the lake'));
    await expect.poll(() => badge(container)).not.toBeNull();

    eventManager.emit('AssetUpdate', withDescription(' '));
    await expect.poll(() => badge(container)).toBeNull();
  });
});
