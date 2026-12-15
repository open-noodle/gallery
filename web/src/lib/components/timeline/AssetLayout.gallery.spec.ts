import Host from '#lib/gallery/__mocks__/asset-layout-months.host.stub.svelte';
import { reactiveProps } from '#lib/gallery/__mocks__/reactive-props.svelte.ts';
import type { VirtualScrollManager } from '#lib/managers/VirtualScrollManager/VirtualScrollManager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import { ViewerAsset } from '#lib/managers/timeline-manager/viewer-asset.svelte.ts';
import { flushSync, tick } from 'svelte';
import { render } from 'vitest-browser-svelte';

const month = (prefix: string, count: number) => ({
  viewerAssets: Array.from({ length: count }, (_, index) => {
    const viewerAsset = new ViewerAsset({ id: `${prefix}-${index}` } as TimelineAsset);
    viewerAsset.position = { top: 0, left: index * 110, width: 100, height: 100 };
    return viewerAsset;
  }),
});

const tiles = (prefix: string) => document.querySelectorAll(`[data-asset-id^="${CSS.escape(prefix)}-"]`).length;

describe('AssetLayout month removal (#1409)', () => {
  // A reload swaps every month in one update. When one removed month finishes its outros at once (a skeleton,
  // or transitions suspended) and another animates them, Svelte <5.60 never destroys either month (sveltejs/svelte
  // 19042), so the old grid stays drawn over the new results until the page reloads.
  it('removes every month of a reload, including ones whose tiles were animating', async () => {
    const manager = { suspendTransitions: false } as VirtualScrollManager;
    const state = reactiveProps({ months: [month('empty', 0), month('old', 3)] });
    await render(Host, { data: state, manager });
    await tick();
    expect(tiles('old')).toBe(3);

    state.months = [month('new', 2)];
    flushSync();

    await expect.poll(() => tiles('old'), { timeout: 2000 }).toBe(0);
    expect(tiles('new')).toBe(2);
  });
});
