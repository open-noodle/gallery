import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { setAssetPrivate, setPrivate, undoPrivate } from '#lib/gallery/private-mode/mark-private.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { toastManager } from '@immich/ui';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

vi.mock('@immich/ui', async (importOriginal: () => Promise<typeof import('@immich/ui')>) => {
  const actual = await importOriginal();
  return { ...actual, toastManager: { primary: vi.fn(), warning: vi.fn(), danger: vi.fn() } };
});

const handleError = vi.hoisted(() => vi.fn());
vi.mock('#lib/utils/handle-error.js', () => ({ handleError }));

const fake = privateMode as unknown as FakePrivateMode;
const forbidden = () => Object.assign(new Error('Unlock private mode first'), { status: 403 });

type ToastButton = { label: string; onclick: () => void };
const undoButton = () => {
  const [[toast]] = vi.mocked(toastManager.primary).mock.calls as unknown as [
    [{ button: (close: () => void) => ToastButton }],
  ];
  return toast.button(() => {});
};

describe('setPrivate', () => {
  beforeEach(() => {
    vi.mocked(toastManager.primary).mockReset();
    vi.mocked(toastManager.warning).mockReset();
    sdkMock.updatePrivate.mockReset().mockResolvedValue(undefined as never);
    sdkMock.isHttpError.mockImplementation((error) => typeof (error as { status?: unknown })?.status === 'number');
  });

  it('takes photos marked while locked out of every view, with an Undo', async () => {
    fake.reset(privateModeState());
    const emit = vi.spyOn(eventManager, 'emit');
    const assets = [factory.timelineAsset(), factory.timelineAsset()];
    const ids = assets.map(({ id }) => id);

    await setPrivate(assets, true);

    expect(sdkMock.updatePrivate).toHaveBeenCalledWith({ assetPrivateUpdateDto: { ids, isPrivate: true } });
    expect(emit).toHaveBeenCalledWith('AssetsDelete', ids);
    expect(undoButton().label).toBe('undo');
    emit.mockRestore();
  });

  it('keeps photos marked while unlocked in view, with their badge', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const emit = vi.spyOn(eventManager, 'emit');
    const [asset] = [factory.timelineAsset()];

    await setPrivate([asset], true);

    expect(emit).not.toHaveBeenCalledWith('AssetsDelete', expect.anything());
    expect(fake.isPrivate(asset)).toBe(true);
    emit.mockRestore();
  });

  it('reports a failed mark and keeps the photos as they were', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const error = Object.assign(new Error('Server error'), { status: 500 });
    sdkMock.updatePrivate.mockRejectedValueOnce(error);
    const asset = factory.timelineAsset();

    expect(await setPrivate([asset], true)).toEqual([]);

    expect(handleError).toHaveBeenCalledWith(error, 'private_mode_error_mark');
    expect(fake.isPrivate(asset)).toBe(false);
    expect(fake.refresh).not.toHaveBeenCalled();
  });

  it('skips photos already in the requested state', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    await setPrivate([factory.timelineAsset({ isPrivate: true })], true);
    expect(sdkMock.updatePrivate).not.toHaveBeenCalled();
  });

  it('Undo unmarks the photos and puts them back', async () => {
    fake.reset(privateModeState());
    const onUndo = vi.fn();
    const assets = [factory.timelineAsset()];
    await setPrivate(assets, true, { onUndo });

    undoButton().onclick();

    await vi.waitFor(() => expect(onUndo).toHaveBeenCalledWith(assets));
    expect(sdkMock.updatePrivate).toHaveBeenLastCalledWith({
      assetPrivateUpdateDto: { ids: [assets[0].id], isPrivate: false },
    });
    expect(fake.isPrivate(assets[0])).toBe(false);
    expect(fake.reloadViews).not.toHaveBeenCalled();
  });

  it('Undo without a way to put the photos back reloads the views', async () => {
    fake.reset(privateModeState());

    await undoPrivate([factory.timelineAsset()]);

    expect(fake.reloadViews).toHaveBeenCalledTimes(1);
  });

  it('says so when Undo comes too late for the server', async () => {
    fake.reset(privateModeState());
    sdkMock.updatePrivate.mockRejectedValueOnce(forbidden());
    const onUndo = vi.fn();

    await undoPrivate([factory.timelineAsset()], onUndo);

    expect(toastManager.warning).toHaveBeenCalledWith('private_mode_undo_expired');
    expect(onUndo).not.toHaveBeenCalled();
  });
});

describe('setAssetPrivate', () => {
  beforeEach(() => {
    sdkMock.updatePrivate.mockReset().mockResolvedValue(undefined as never);
  });

  it('takes the open photo out of the viewer when marked while locked, like the Locked Folder', async () => {
    const emit = vi.spyOn(assetViewerManager, 'emit');
    const asset = factory.asset();

    fake.reset(privateModeState({ unlocked: true }));
    await setAssetPrivate(asset, factory.timelineAsset({ id: asset.id }), true);
    expect(emit).not.toHaveBeenCalledWith('AssetLeave', expect.anything());

    fake.reset(privateModeState());
    await setAssetPrivate(asset, factory.timelineAsset({ id: asset.id }), true);
    expect(emit).toHaveBeenCalledWith('AssetLeave', { asset, reason: 'lock' });
    emit.mockRestore();
  });
});
