import SpaceBadge from '#lib/gallery/space-badge/SpaceBadge.svelte';
import SpaceBadgeSetting from '#lib/gallery/space-badge/SpaceBadgeSetting.svelte';
import { spaceBadges } from '#lib/gallery/space-badge/space-badges.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';

describe('space icon on thumbnails in the demo', () => {
  beforeEach(() => {
    vi.spyOn(spaceBadges, 'request').mockReturnValue();
    vi.spyOn(spaceBadges, 'spacesOf').mockReturnValue([factory.sharedSpace({ id: 'family' })]);
  });
  afterEach(() => {
    authManager.isDemo = false;
    vi.restoreAllMocks();
  });

  it('is hidden in the demo, without asking the server', async () => {
    authManager.isDemo = true;
    const { container } = await render(SpaceBadge, { assetId: 'a' });
    expect(container.querySelector('[data-space-badge]')).toBeNull();
    expect(spaceBadges.request).not.toHaveBeenCalled();
  });

  it('still shows outside the demo', async () => {
    const { container } = await render(SpaceBadge, { assetId: 'a' });
    expect(container.querySelector('[data-space-badge]')).not.toBeNull();
  });

  it('has its switch only outside the demo', async () => {
    const normal = await render(SpaceBadgeSetting);
    expect(normal.container.querySelector('[role="switch"]')).not.toBeNull();
    authManager.isDemo = true;
    const demo = await render(SpaceBadgeSetting);
    expect(demo.container.querySelector('[role="switch"]')).toBeNull();
  });
});
