import '#lib/managers/edit/edit-manager.svelte.ts';
import { ResizeBoundary, transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetEditAction } from '@immich/sdk';
import { tick } from 'svelte';
import { render } from 'vitest-browser-svelte';

const asset = factory.asset({ exifInfo: { exifImageWidth: 4000, exifImageHeight: 3000 } });
const crop = { action: AssetEditAction.Crop as const, parameters: { x: 100, y: 200, width: 1000, height: 900 } };

const mouse = (x: number, y: number) => new MouseEvent('mousemove', { clientX: x, clientY: y });
const drag = () => {
  transformManager.handleMouseDownOn(new MouseEvent('mousedown'), ResizeBoundary.BottomRight);
  transformManager.handleMouseMove(mouse(300, 200));
  transformManager.handleMouseUp();
};
const move = () => {
  transformManager.handleMouseDownOn(new MouseEvent('mousedown'), ResizeBoundary.None);
  transformManager.handleMouseMove(mouse(50, 40));
  transformManager.handleMouseUp();
};

/** The preview, as it arrives: the crop tool measures it. */
const load = (edits: Parameters<typeof transformManager.onImageLoad>[0]) => {
  Object.defineProperties(transformManager.imgElement!, { width: { value: 1440 }, height: { value: 1080 } });
  transformManager.onImageLoad(edits);
};

// The preview has no server here, so it never loads by itself, like a slow picture (#1752).
describe('cropping before the preview has loaded', () => {
  let cropArea: HTMLElement;

  beforeEach(() => {
    cropArea = document.createElement('div');
    cropArea.style.cssText = 'position: fixed; top: 0; left: 0; width: 800px; height: 600px';
    document.body.append(cropArea);
    transformManager.reset();
    transformManager.cropAreaEl = cropArea;
  });

  afterEach(() => {
    transformManager.onDeactivate();
    cropArea.remove();
  });

  it('sends no crop, whatever is dragged, chosen or resized', async () => {
    await transformManager.onActivate(asset, []);
    drag();
    transformManager.setAspectRatio('4:5');
    transformManager.resizeCanvas();

    expect(transformManager.edits).toEqual([]);
  });

  it('keeps the crop the photo has when it is rotated', async () => {
    await transformManager.onActivate(asset, [crop]);
    await transformManager.rotate(90);

    expect(transformManager.edits).toEqual([crop, { action: AssetEditAction.Rotate, parameters: { angle: 90 } }]);
  });

  it('drops that crop on reset', async () => {
    await transformManager.onActivate(asset, [crop]);
    await transformManager.resetAllChanges();

    expect(transformManager.edits).toEqual([]);
  });

  // The report: it sent { x: 0, y: 0, width: null, height: null }.
  it('waits for the photo on screen too, which gives the frame its size', async () => {
    cropArea.style.width = '0';
    await transformManager.onActivate(asset, []);
    load([]);
    cropArea.style.width = '800px';
    drag();
    move();
    expect(JSON.stringify(transformManager.edits)).toBe('[]');

    transformManager.onImageLoad();
    expect(transformManager.region).toEqual({ x: 0, y: 0, width: 800, height: 600 });
  });

  it('crops once it has loaded, after a rotation before that', async () => {
    await transformManager.onActivate(asset, []);
    await transformManager.rotate(360);
    load([]);
    expect(transformManager.region).toEqual({ x: 0, y: 0, width: 800, height: 600 });

    drag();
    expect(transformManager.edits).toEqual([
      { action: AssetEditAction.Crop, parameters: { x: 0, y: 0, width: 1500, height: 1000 } },
    ]);
  });
});

// A browser may answer a request with CORS from the cached copy of one without, and then has to refuse it.
it('shows the preview with CORS, as the crop tool loads it', async () => {
  // Not at the top: it has to load after the edit manager, which imports the crop tool too.
  const { default: CropArea } = await import('#lib/components/asset-viewer/editor/transform-tool/CropArea.svelte');
  const { container } = await render(CropArea, { asset });
  await tick();

  expect(container.querySelector('img')!.crossOrigin).toBe('anonymous');
});
