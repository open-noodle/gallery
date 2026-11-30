import FaceCrop from '#lib/components/faces-page/face-crop.svelte';
import { describe, expect, it } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const face = {
  assetId: 'asset-1',
  imageWidth: 1000,
  imageHeight: 1000,
  boundingBoxX1: 0,
  boundingBoxX2: 250,
  boundingBoxY1: 0,
  boundingBoxY2: 250,
};

describe('FaceCrop', () => {
  it('renders a labelled image element backed by the asset media URL and crop transform', async () => {
    await render(FaceCrop, { props: { face, label: 'Suggested face' } });
    const el = await page.getByRole('img', { name: 'Suggested face' }).findElement();
    const style = el.getAttribute('style') ?? '';
    // getFaceCropTransform with bw=bh=0.25 → 400% / 0% 0%
    expect(style).toContain('background-size: 400% 400%');
    expect(style).toContain('background-position: 0% 0%');
    // asset media URL (NOT a person thumbnail) — assert the asset id is in the url
    expect(style).toContain('asset-1');
    expect(style).toContain('background-image');
  });

  // #1363: a video face's box is measured on its own frame, so cutting it out of the poster shows something else.
  it.each([
    { name: 'a video face', videoFrameTime: 0 },
    { name: 'a video face whose moment is trimmed away', videoFrameTime: null },
  ])('shows the server crop of $name, whole', async ({ videoFrameTime }) => {
    await render(FaceCrop, {
      props: { face: { ...face, assetFaceId: 'face-1', videoFrameTime }, label: 'Suggested face' },
    });
    const el = await page.getByRole('img', { name: 'Suggested face' }).findElement();
    const { backgroundImage, backgroundSize, backgroundPosition } = (el as HTMLElement).style;
    expect(backgroundImage).toContain('/faces/face-1/thumbnail?');
    expect(backgroundImage).not.toContain('asset-1');
    expect(backgroundSize).toBe('cover');
    expect(backgroundPosition).toMatch(/^center/);
  });

  it('asks for a new crop when the face has moved to another frame', async () => {
    const props = (boundingBoxX2: number) => ({
      face: { ...face, boundingBoxX2, assetFaceId: 'face-1', videoFrameTime: 1 },
      label: 'Suggested face',
    });
    const { rerender } = await render(FaceCrop, { props: props(250) });
    const el = (await page.getByRole('img', { name: 'Suggested face' }).findElement()) as HTMLElement;
    const before = el.style.backgroundImage;
    await rerender(props(260));
    expect(el.style.backgroundImage).not.toBe(before);
  });
});
