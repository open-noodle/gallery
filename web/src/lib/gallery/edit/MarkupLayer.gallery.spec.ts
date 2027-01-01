import MarkupLayer from '#lib/gallery/edit/MarkupLayer.svelte';
import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { markupTools } from '#lib/gallery/edit/markup-tools.svelte.ts';
import { MarkupKind } from '@immich/sdk';
import { tick } from 'svelte';
import { render } from 'vitest-browser-svelte';
import { userEvent } from 'vitest/browser';

// First, as in the app: the editor's modules import each other.
await vi.hoisted(() => import('#lib/managers/edit/edit-manager.svelte.ts'));

describe('MarkupLayer', () => {
  beforeEach(() => {
    imageAdjustManager.mode = 'markup';
    imageAdjustManager.marks = [];
    imageAdjustManager.selectedMark = -1;
  });

  it('takes the keys for a shape that was just added, before anyone clicks it', async () => {
    const { getByTestId } = await render(MarkupLayer);
    markupTools.add(MarkupKind.Star);
    await tick();

    expect(document.activeElement).toBe(getByTestId('markup-pad').element());
    await userEvent.keyboard('{Delete}');
    expect(imageAdjustManager.marks).toEqual([]);

    // Once more: the next one has the same place in the list.
    markupTools.add(MarkupKind.Box);
    await tick();
    await userEvent.keyboard('{Backspace}');
    expect(imageAdjustManager.marks).toEqual([]);
  });

  it('leaves the keys to the field of a text', async () => {
    const { getByTestId } = await render(MarkupLayer);
    markupTools.add(MarkupKind.Text, 'Your text');
    await tick();

    expect(document.activeElement).not.toBe(getByTestId('markup-pad').element());
  });
});
