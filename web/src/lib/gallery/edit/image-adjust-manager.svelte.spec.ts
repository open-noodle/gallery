import { ImageAdjustManager, withImageAdjust } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { NEUTRAL_IMAGE_ADJUST, imageAdjustFilter } from '#lib/gallery/edit/image-adjust.ts';
import type { EditToolManager } from '#lib/managers/edit/edit-manager.svelte.ts';
import { waitForWebsocketEvent } from '#lib/stores/websocket.ts';
import { factory } from '#test/unit/factories.ts';
import {
  MarkupKind,
  editAsset,
  getAssetAdjust,
  getAssetMarkup,
  removeAssetAdjust,
  removeAssetEdits,
  removeAssetMarkup,
  updateAssetAdjust,
  updateAssetMarkup,
  type MarkupMark,
} from '@immich/sdk';

// Browser mode cannot automock `@immich/sdk` (its build uses `export *`): replace each function with a mock.
vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocks = Object.fromEntries(
    Object.entries(module)
      .filter(([, value]) => typeof value === 'function')
      .map(([key]) => [key, vi.fn()]),
  );
  return { ...module, ...mocks };
});
// How a mark is drawn is tested in markup.gallery.spec.ts.
vi.mock('#lib/gallery/edit/markup-drawing.js', () => ({
  drawMarkup: vi.fn((marks: MarkupMark[], degrees: number) => Promise.resolve({ marks, ink: `ink at ${degrees}` })),
}));
// Browser mode rejects an import of a name the mock does not export, so keep the module's other exports.
vi.mock('#lib/stores/websocket.js', async (importOriginal) => ({
  ...(await importOriginal<typeof import('#lib/stores/websocket.ts')>()),
  waitForWebsocketEvent: vi.fn(),
}));

const waitForEditReady = vi.mocked(waitForWebsocketEvent);

const stored = { ...NEUTRAL_IMAGE_ADJUST, exposure: 15, contrast: -5, saturation: 40, invert: true };

const transformTool = (overrides: Partial<EditToolManager> = {}): EditToolManager => ({
  onActivate: vi.fn(),
  onDeactivate: vi.fn(),
  resetAllChanges: vi.fn(),
  hasChanges: false,
  canReset: false,
  edits: [],
  ...overrides,
});

describe('imageAdjustFilter', () => {
  it('is empty for a neutral adjustment', () => {
    expect(imageAdjustFilter(NEUTRAL_IMAGE_ADJUST)).toBe('');
  });

  it('orders the functions as the server renders them: saturate, invert, brightness, contrast', () => {
    expect(
      imageAdjustFilter({ ...NEUTRAL_IMAGE_ADJUST, exposure: 20, contrast: 30, saturation: -50, invert: true }),
    ).toBe('saturate(0.5) invert(1) brightness(1.2) contrast(1.3)');
  });
});

describe(ImageAdjustManager.name, () => {
  let manager: ImageAdjustManager;

  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(getAssetMarkup).mockResolvedValue({ marks: [] });
    manager = new ImageAdjustManager();
  });

  it('loads the stored adjustment without counting it as a change', async () => {
    vi.mocked(getAssetAdjust).mockResolvedValue(stored);

    await manager.load('asset-1');

    expect(manager.current).toEqual(stored);
    expect(manager.hasChanges).toBe(false);
    expect(manager.canReset).toBe(true);
  });

  it('counts a slider move as a change, and moving it back as none', async () => {
    vi.mocked(getAssetAdjust).mockResolvedValue(stored);
    await manager.load('asset-1');

    manager.current.exposure = 30;
    expect(manager.hasChanges).toBe(true);

    manager.current.exposure = 15;
    expect(manager.hasChanges).toBe(false);
  });

  it('falls back to neutral when the adjustment cannot be loaded', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    vi.mocked(getAssetAdjust).mockRejectedValue(new Error('offline'));

    await manager.load('asset-1');

    expect(manager.current).toEqual(NEUTRAL_IMAGE_ADJUST);
  });

  it('saves nothing when nothing changed', async () => {
    await expect(manager.save('asset-1')).resolves.toBe(false);
    expect(updateAssetAdjust).not.toHaveBeenCalled();
    expect(removeAssetAdjust).not.toHaveBeenCalled();
  });

  it('puts a changed adjustment', async () => {
    manager.current.invert = true;

    await expect(manager.save('asset-1')).resolves.toBe(true);

    expect(updateAssetAdjust).toHaveBeenCalledWith({
      id: 'asset-1',
      assetImageAdjustDto: { ...NEUTRAL_IMAGE_ADJUST, invert: true },
    });
    expect(manager.hasChanges).toBe(false);
  });

  it('deletes the adjustment once everything is back at neutral', async () => {
    vi.mocked(getAssetAdjust).mockResolvedValue(stored);
    await manager.load('asset-1');

    manager.resetAllChanges();
    await manager.save('asset-1');

    expect(removeAssetAdjust).toHaveBeenCalledWith({ id: 'asset-1' });
    expect(updateAssetAdjust).not.toHaveBeenCalled();
  });

  it('previews the current values', () => {
    manager.current.saturation = -100;
    expect(manager.filter).toBe('saturate(0)');
  });

  it('reads a value an older server does not send as zero', async () => {
    vi.mocked(getAssetAdjust).mockResolvedValue({ exposure: 15, contrast: 0, saturation: 0, invert: false });

    await manager.load('asset-1');

    expect(manager.current).toEqual({ ...NEUTRAL_IMAGE_ADJUST, exposure: 15 });
    expect(manager.hasChanges).toBe(false);
  });

  it('keeps the steps in order, one for each control', () => {
    manager.applyLook('film');
    manager.applyLook('film', 60);
    manager.current.exposure = 5;
    manager.commit('exposure');
    manager.current.exposure = 12;
    manager.commit('exposure');
    manager.current.invert = true;
    manager.commit('invert');

    expect(manager.steps.map(({ control }) => control)).toEqual(['opened', 'look', 'exposure', 'invert']);
    expect(manager.steps[1]).toMatchObject({ look: 'film', strength: 60 });
    expect(manager.steps[2].state.exposure).toBe(12);
  });

  it('goes back to any step, and drops the undone ones on a new change', () => {
    manager.applyLook('mono');
    manager.current.fade = 20;
    manager.commit('fade');

    manager.undo();
    expect(manager.current).toMatchObject({ saturation: -100, fade: 0 });
    expect(manager.canRedo).toBe(true);
    manager.redo();
    expect(manager.current.fade).toBe(20);
    manager.jumpTo(0);
    expect(manager.canReset).toBe(false);
    expect(manager.canUndo).toBe(false);

    manager.applyLook('warm');
    expect(manager.steps.map(({ look }) => look)).toEqual([undefined, 'warm']);
    expect(manager.canRedo).toBe(false);
  });

  it('changes nothing in the history when a step is read after a later change', () => {
    manager.applyLook('vivid');
    const { vibrance } = manager.steps[1].state;
    manager.current.vibrance = -40;
    expect(manager.steps[1].state.vibrance).toBe(vibrance);
  });

  it('takes the filter away while comparing, and hides the photo under the drawn preview', () => {
    manager.current.saturation = -100;
    manager.isComparing = true;
    expect(manager.filter).toBe('');

    manager.isComparing = false;
    manager.current.fade = 30;
    expect(manager.filter).toBe('saturate(0)');
    manager.hasPixels = true;
    expect(manager.isDrawn).toBe(true);
    expect(manager.filter).toBe('opacity(0)');
  });

  it('does not count a hidden color as a change', () => {
    manager.channels.red = false;
    expect(manager.needsPixels).toBe(true);
    expect(manager.hasChanges).toBe(false);
  });

  it('returns to the sliders and neutral values on reset', () => {
    manager.mode = 'crop';
    manager.current.contrast = 10;

    manager.reset();

    expect(manager.mode).toBe('edit');
    expect(manager.canReset).toBe(false);
    expect(manager.hasChanges).toBe(false);
  });
});

describe('withImageAdjust', () => {
  let adjust: ImageAdjustManager;
  const asset = factory.asset();

  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(getAssetMarkup).mockResolvedValue({ marks: [] });
    adjust = new ImageAdjustManager();
    vi.mocked(getAssetAdjust).mockResolvedValue(NEUTRAL_IMAGE_ADJUST);
    waitForEditReady.mockResolvedValue(undefined as never);
  });

  it('activates both the transform tool and the adjustment', async () => {
    const transform = transformTool();
    vi.mocked(getAssetAdjust).mockResolvedValue(stored);

    await withImageAdjust(transform, adjust).onActivate(asset, []);

    expect(transform.onActivate).toHaveBeenCalledWith(asset, []);
    expect(adjust.current).toEqual(stored);
  });

  it('reports a slider change as an unsaved change of the tool', () => {
    const tool = withImageAdjust(transformTool(), adjust);
    expect(tool.hasChanges).toBe(false);

    adjust.current.exposure = 5;

    expect(tool.hasChanges).toBe(true);
    expect(tool.canReset).toBe(true);
  });

  it('resets both on reset all', async () => {
    const transform = transformTool();
    adjust.current.invert = true;

    await withImageAdjust(transform, adjust).resetAllChanges();

    expect(transform.resetAllChanges).toHaveBeenCalled();
    expect(adjust.canReset).toBe(false);
  });

  it('saves crop/rotate/mirror through Immich when the adjustment did not change', async () => {
    const edits = [{ action: 'rotate', parameters: { angle: 90 } }] as EditToolManager['edits'];

    await withImageAdjust(transformTool({ hasChanges: true, edits }), adjust).save!(asset.id);

    expect(editAsset).toHaveBeenCalledWith({ id: asset.id, assetEditsCreateDto: { edits } });
    expect(updateAssetAdjust).not.toHaveBeenCalled();
    // EditManager's own listener waits for this job.
    expect(waitForEditReady).not.toHaveBeenCalled();
  });

  it('keeps Immich behaviour for a save with no changes at all', async () => {
    await withImageAdjust(transformTool(), adjust).save!(asset.id);

    expect(removeAssetEdits).toHaveBeenCalledWith({ id: asset.id });
  });

  it('saves only the adjustment when only the sliders moved', async () => {
    adjust.current.exposure = 10;

    await withImageAdjust(transformTool(), adjust).save!(asset.id);

    expect(updateAssetAdjust).toHaveBeenCalled();
    expect(editAsset).not.toHaveBeenCalled();
    expect(removeAssetEdits).not.toHaveBeenCalled();
  });

  it('waits for the adjustment job before saving crop/rotate/mirror, then for that job', async () => {
    const order: string[] = [];
    vi.mocked(updateAssetAdjust).mockImplementation(() => {
      order.push('adjust');
      return Promise.resolve(stored);
    });
    vi.mocked(editAsset).mockImplementation(() => {
      order.push('edit');
      return Promise.resolve({ assetId: asset.id, edits: [] });
    });
    waitForEditReady.mockImplementation(() => {
      order.push('wait');
      return Promise.resolve(undefined as never);
    });
    const edits = [{ action: 'rotate', parameters: { angle: 90 } }] as EditToolManager['edits'];
    adjust.current.invert = true;

    await withImageAdjust(transformTool({ hasChanges: true, edits }), adjust).save!(asset.id);

    expect(order).toEqual(['wait', 'adjust', 'wait', 'edit']);
    expect(waitForEditReady).toHaveBeenCalledWith('AssetEditReadyV2', expect.any(Function), expect.any(Number));
  });

  it('also saves a reset crop/rotate/mirror, which does not count as a change of the transform tool', async () => {
    const rotate = [{ action: 'rotate', parameters: { angle: 90 } }] as EditToolManager['edits'];
    const transform = transformTool({ edits: rotate });
    const tool = withImageAdjust(transform, adjust);
    vi.mocked(getAssetAdjust).mockResolvedValue(stored);
    await tool.onActivate(asset, rotate);

    // Reset changes: the tool's edits are gone, its hasChanges stays false.
    transform.edits = [];
    adjust.resetAllChanges();
    await tool.save!(asset.id);

    expect(removeAssetAdjust).toHaveBeenCalledWith({ id: asset.id });
    expect(removeAssetEdits).toHaveBeenCalledWith({ id: asset.id });
  });

  it('does not re-save crop/rotate/mirror the tool opened with', async () => {
    const rotate = [{ action: 'rotate', parameters: { angle: 90 } }] as EditToolManager['edits'];
    const tool = withImageAdjust(transformTool({ edits: rotate }), adjust);
    await tool.onActivate(asset, [{ id: 'edit-1', action: 'rotate', parameters: { angle: 90 } }] as never);

    adjust.current.exposure = 10;
    await tool.save!(asset.id);

    expect(updateAssetAdjust).toHaveBeenCalled();
    expect(editAsset).not.toHaveBeenCalled();
  });

  it('does not save crop/rotate/mirror when the adjustment job never finishes', async () => {
    waitForEditReady.mockRejectedValue(new Error('Timeout waiting for event: AssetEditReadyV2'));
    adjust.current.invert = true;

    await expect(withImageAdjust(transformTool({ hasChanges: true }), adjust).save!(asset.id)).rejects.toThrow(
      'Timeout',
    );

    expect(updateAssetAdjust).toHaveBeenCalled();
    expect(removeAssetEdits).not.toHaveBeenCalled();
  });
});

describe('markup', () => {
  const line = (x: number): MarkupMark => ({
    kind: MarkupKind.Pen,
    color: '#e5383b',
    width: 6,
    opacity: 100,
    points: [x, 0.1, x, 0.9],
  });
  const [first, second] = [line(0.2), line(0.8)];
  let manager: ImageAdjustManager;

  beforeEach(async () => {
    vi.clearAllMocks();
    vi.mocked(getAssetAdjust).mockResolvedValue(NEUTRAL_IMAGE_ADJUST);
    vi.mocked(getAssetMarkup).mockResolvedValue({ marks: [first] });
    waitForEditReady.mockResolvedValue(undefined);
    manager = new ImageAdjustManager();
    await manager.load('asset-1');
  });

  const draw = (mark: MarkupMark) => {
    manager.marks = [...manager.marks, mark];
    manager.commitMarks(mark.kind);
  };

  it('loads what is drawn without counting it as a change', () => {
    expect(manager.marks).toEqual([first]);
    expect(manager.canMarkUp).toBe(true);
    expect(manager.hasChanges).toBe(false);
    expect(manager.canReset).toBe(true);
  });

  it('cannot draw when a server does not say what is drawn already: saving would replace it', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    vi.mocked(getAssetMarkup).mockRejectedValue(new Error('404'));

    await manager.load('asset-1');

    expect(manager.canMarkUp).toBe(false);
    expect(manager.marks).toEqual([]);
  });

  it('keeps every line as its own step, and undoes them one at a time', () => {
    draw(second);
    draw(line(0.5));
    manager.selectedMark = 2;
    expect(manager.steps).toHaveLength(3);

    manager.undo();
    expect(manager.marks).toEqual([first, second]);
    expect(manager.selectedMark).toBe(-1);

    manager.undo();
    expect(manager.marks).toEqual([first]);
    expect(manager.hasChanges).toBe(false);

    manager.redo();
    expect(manager.marks).toEqual([first, second]);
  });

  it('makes one step of changing the same thing twice', () => {
    for (const width of [10, 20]) {
      manager.marks = [{ ...first, width }];
      manager.commitMarks('changed', '0:width');
    }
    expect(manager.steps).toHaveLength(2);

    manager.marks = [{ ...first, width: 20, color: '#111111' }];
    manager.commitMarks('changed', '0:color');
    expect(manager.steps).toHaveLength(3);
  });

  it('saves only what is drawn when nothing else changed', async () => {
    const tool = withImageAdjust(transformTool(), manager);
    draw(second);

    await tool.save!('asset-1');

    expect(updateAssetMarkup).toHaveBeenCalledWith({
      id: 'asset-1',
      assetMarkupDto: { marks: [first, second], ink: 'ink at 0' },
    });
    expect(updateAssetAdjust).not.toHaveBeenCalled();
    expect(removeAssetEdits).not.toHaveBeenCalled();
    expect(waitForEditReady).not.toHaveBeenCalled();
    expect(manager.hasChanges).toBe(false);
  });

  it('removes the drawing once nothing is left of it', async () => {
    const tool = withImageAdjust(transformTool(), manager);
    manager.resetAllChanges();

    await tool.save!('asset-1');

    expect(removeAssetMarkup).toHaveBeenCalledWith({ id: 'asset-1' });
    expect(updateAssetMarkup).not.toHaveBeenCalled();
  });

  it('saves the drawing, the colors and the turn one after another', async () => {
    const order: string[] = [];
    vi.mocked(updateAssetMarkup).mockImplementation(() => Promise.resolve(void order.push('markup') as never));
    vi.mocked(updateAssetAdjust).mockImplementation(() => Promise.resolve(void order.push('adjust') as never));
    vi.mocked(editAsset).mockImplementation(() => Promise.resolve(void order.push('transform') as never));
    waitForEditReady.mockImplementation(() => Promise.resolve(void order.push('wait')));
    const edits = [{ action: 'rotate', parameters: { angle: 90 } }] as never;
    const tool = withImageAdjust(transformTool({ hasChanges: true, edits }), manager);
    draw(second);
    manager.current.exposure = 10;

    await tool.save!('asset-1');

    expect(order).toEqual(['wait', 'markup', 'wait', 'adjust', 'wait', 'transform']);
  });

  it('draws again what is upright when the photo turns under it, but not for a crop', async () => {
    const crop = { action: 'crop', parameters: { x: 0, y: 0, width: 5, height: 5 } };
    const cropped = withImageAdjust(transformTool({ hasChanges: true, edits: [crop] as never }), manager);
    await cropped.save!('asset-1');
    expect(editAsset).toHaveBeenCalledTimes(1);
    expect(updateAssetMarkup).not.toHaveBeenCalled();

    const turn = { action: 'rotate', parameters: { angle: 90 } };
    const turned = withImageAdjust(transformTool({ hasChanges: true, edits: [turn] as never }), manager);
    await turned.save!('asset-1');
    expect(updateAssetMarkup).toHaveBeenCalledTimes(1);

    manager.current.straighten = 5;
    await turned.save!('asset-1');
    expect(updateAssetMarkup).toHaveBeenLastCalledWith({
      id: 'asset-1',
      assetMarkupDto: { marks: [first], ink: 'ink at 5' },
    });
  });
});
