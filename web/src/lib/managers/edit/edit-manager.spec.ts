import { websocketMock } from '#lib/gallery/__mocks__/websocket.mock.ts';
import { EditManager, EditToolType } from '#lib/managers/edit/edit-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { factory } from '#test/unit/factories.ts';
import { editAsset, getAssetInfo, removeAssetEdits } from '@immich/sdk';
import { toastManager } from '@immich/ui';
import type { MessageFormatter } from 'svelte-i18n';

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
vi.mock(import('#lib/stores/websocket.ts'), async (importOriginal) => {
  const module = await importOriginal();
  return Object.fromEntries(
    Object.entries(module).map(([key, value]) => [key, typeof value === 'function' ? vi.fn() : value]),
  ) as unknown as typeof module;
});
vi.mock('#lib/utils/i18n.js', async (importOriginal) => ({
  ...(await importOriginal<typeof import('#lib/utils/i18n.ts')>()),
  getFormatter: vi.fn(),
  getPreferredLocale: vi.fn(),
}));
// Browser mode rejects an import of a name the mock does not export, so keep the module's other exports.
vi.mock('@immich/ui', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/ui')>()),
  toastManager: { success: vi.fn(), danger: vi.fn(), primary: vi.fn() },
  modalManager: { show: vi.fn() },
  ConfirmModal: {},
}));
vi.mock('#lib/managers/event-manager.svelte.js', () => ({
  eventManager: { emit: vi.fn(), on: vi.fn() },
}));
vi.mock('#lib/managers/edit/transform-manager.svelte.js', () => ({
  transformManager: {
    onActivate: vi.fn(),
    onDeactivate: vi.fn(),
    resetAllChanges: vi.fn(),
    hasChanges: false,
    canReset: false,
    edits: [],
  },
}));
vi.mock('#lib/components/asset-viewer/editor/transform-tool/transform-tool.svelte', () => ({
  default: {},
}));
vi.mock('#lib/managers/edit/trim-manager.svelte.js', () => ({
  trimManager: {
    onActivate: vi.fn(),
    onDeactivate: vi.fn(),
    resetAllChanges: vi.fn(),
    hasChanges: false,
    canReset: false,
    edits: [],
  },
}));
vi.mock('#lib/components/asset-viewer/editor/trim-tool/trim-tool.svelte', () => ({
  default: {},
}));

describe('EditManager', () => {
  let editManager: EditManager;

  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(getFormatter).mockResolvedValue(((key: string) => key) as MessageFormatter);
    websocketMock.waitForWebsocketEvent.mockResolvedValue(undefined as never);
    editManager = new EditManager();
  });

  describe('applyEdits', () => {
    const save: Parameters<EditManager['applyEdits']>[0] = (id, edits) =>
      edits.length === 0 ? removeAssetEdits({ id }) : editAsset({ id, assetEditsCreateDto: { edits } });

    it('should return false if no current asset', async () => {
      const result = await editManager.applyEdits(save);
      expect(result).toBe(false);
    });

    it('should call editAsset and emit AssetUpdate on success', async () => {
      const asset = factory.asset();
      const refreshedAsset = factory.asset({ id: asset.id, thumbhash: 'new-thumbhash' });
      vi.mocked(editAsset).mockResolvedValue(undefined as never);
      vi.mocked(getAssetInfo).mockResolvedValue(refreshedAsset);

      editManager.currentAsset = asset;
      const result = await editManager.applyEdits(save);

      expect(result).toBe(true);
      expect(getAssetInfo).toHaveBeenCalledWith({ id: asset.id });
      expect(eventManager.emit).toHaveBeenCalledWith('AssetUpdate', refreshedAsset);
      expect(eventManager.emit).toHaveBeenCalledWith('AssetEditsApplied', asset.id);
      expect(toastManager.primary).toHaveBeenCalled();
    });

    it('should emit AssetUpdate before AssetEditsApplied', async () => {
      const asset = factory.asset();
      const refreshedAsset = factory.asset({ id: asset.id });
      vi.mocked(editAsset).mockResolvedValue(undefined as never);
      vi.mocked(getAssetInfo).mockResolvedValue(refreshedAsset);

      const emitCalls: string[] = [];
      vi.mocked(eventManager.emit).mockImplementation(((event: string) => {
        emitCalls.push(event);
      }) as typeof eventManager.emit);

      editManager.currentAsset = asset;
      await editManager.applyEdits(save);

      expect(emitCalls).toEqual(['AssetUpdate', 'AssetEditsApplied']);
    });

    it('should call removeAssetEdits when edits are empty', async () => {
      const asset = factory.asset();
      const refreshedAsset = factory.asset({ id: asset.id });
      vi.mocked(removeAssetEdits).mockResolvedValue(undefined as never);
      vi.mocked(getAssetInfo).mockResolvedValue(refreshedAsset);

      editManager.currentAsset = asset;
      // tools have empty edits by default from the mock
      const result = await editManager.applyEdits(save);

      expect(result).toBe(true);
      expect(removeAssetEdits).toHaveBeenCalledWith({ id: asset.id });
      expect(editAsset).not.toHaveBeenCalled();
    });

    it('should save through the selected tool when it saves itself, and skip the edits endpoints', async () => {
      const asset = factory.asset();
      vi.mocked(getAssetInfo).mockResolvedValue(factory.asset({ id: asset.id }));
      const save = vi.fn().mockResolvedValue(undefined);
      editManager.selectedTool = {
        type: EditToolType.Trim,
        icon: '',
        component: {} as never,
        manager: { ...editManager.tools[1].manager, edits: [], save },
      };

      editManager.currentAsset = asset;
      const result = await editManager.applyEdits(save);

      expect(result).toBe(true);
      expect(save).toHaveBeenCalledWith(asset.id);
      expect(editAsset).not.toHaveBeenCalled();
      expect(removeAssetEdits).not.toHaveBeenCalled();
    });

    it('should return false and show error toast on failure', async () => {
      const asset = factory.asset();
      vi.mocked(removeAssetEdits).mockRejectedValue(new Error('fail'));

      editManager.currentAsset = asset;
      const result = await editManager.applyEdits(save);

      expect(result).toBe(false);
      expect(toastManager.danger).toHaveBeenCalled();
      expect(eventManager.emit).not.toHaveBeenCalled();
    });

    it('should set hasAppliedEdits to true on success', async () => {
      const asset = factory.asset();
      const refreshedAsset = factory.asset({ id: asset.id });
      vi.mocked(editAsset).mockResolvedValue(undefined as never);
      vi.mocked(getAssetInfo).mockResolvedValue(refreshedAsset);

      editManager.currentAsset = asset;
      expect(editManager.hasAppliedEdits).toBe(false);

      await editManager.applyEdits(save);
      expect(editManager.hasAppliedEdits).toBe(true);
    });

    it('should set isApplyingEdits during the operation', async () => {
      const asset = factory.asset();
      const refreshedAsset = factory.asset({ id: asset.id });
      vi.mocked(editAsset).mockResolvedValue(undefined as never);
      vi.mocked(getAssetInfo).mockResolvedValue(refreshedAsset);

      editManager.currentAsset = asset;
      expect(editManager.isApplyingEdits).toBe(false);

      const promise = editManager.applyEdits(save);
      expect(editManager.isApplyingEdits).toBe(true);

      await promise;
      expect(editManager.isApplyingEdits).toBe(false);
    });
  });
});
