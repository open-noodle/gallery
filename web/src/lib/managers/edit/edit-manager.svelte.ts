import TransformTool from '#lib/components/asset-viewer/editor/transform-tool/TransformTool.svelte';
import TrimTool from '#lib/components/asset-viewer/editor/trim-tool/trim-tool.svelte';
import { withImageAdjust } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import { trimManager } from '#lib/managers/edit/trim-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { waitForWebsocketEvent } from '#lib/stores/websocket.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { AssetTypeEnum, getAssetInfo, type AssetEditsCreateDto, type AssetResponseDto } from '@immich/sdk';
import { ConfirmModal, modalManager, toastManager } from '@immich/ui';
import { mdiContentCut, mdiCropRotate } from '@mdi/js';
import type { Component } from 'svelte';

export type EditAction = AssetEditsCreateDto['edits'][number];
export type EditActions = EditAction[];

export interface EditToolManager {
  onActivate: (asset: AssetResponseDto, edits: EditActions) => Promise<void>;
  onDeactivate: () => void;
  resetAllChanges: () => Promise<void>;
  hasChanges: boolean;
  canReset: boolean;
  edits: EditAction[];
  /** Saves the tool's changes itself instead of through the asset edits endpoint. */
  save?: (assetId: string) => Promise<unknown>;
}

export enum EditToolType {
  Transform = 'transform',
  Trim = 'trim',
}

interface EditTool {
  type: EditToolType;
  icon: string;
  component: Component;
  manager: EditToolManager;
}

export class EditManager {
  tools: EditTool[] = [
    {
      type: EditToolType.Transform,
      icon: mdiCropRotate,
      component: TransformTool,
      // Gallery: the Adjust panel's colour adjustment saves with the transform tool.
      manager: withImageAdjust(transformManager),
    },
    {
      type: EditToolType.Trim,
      icon: mdiContentCut,
      component: TrimTool,
      manager: trimManager,
    },
  ];

  currentAsset = $state<AssetResponseDto | null>(null);
  selectedTool = $state<EditTool | null>(null);

  // used to disable multiple confirm dialogs and mouse events while one is open
  isShowingConfirmDialog = $state(false);
  isApplyingEdits = $state(false);
  hasAppliedEdits = $state(false);

  hasUnsavedChanges = $derived(this.tools.some((t) => t.manager.hasChanges) && !this.hasAppliedEdits);
  canReset = $derived(this.tools.some((t) => t.manager.canReset));

  async closeConfirm(): Promise<boolean> {
    // Prevent multiple dialogs (usually happens with rapid escape key presses)
    if (this.isShowingConfirmDialog) {
      return false;
    }

    if (!this.hasUnsavedChanges) {
      return true;
    }

    this.isShowingConfirmDialog = true;

    const t = await getFormatter();

    const confirmed = await modalManager.show(ConfirmModal, {
      title: t('editor_discard_edits_title'),
      prompt: t('editor_discard_edits_prompt'),
      confirmText: t('editor_discard_edits_confirm'),
    });

    this.isShowingConfirmDialog = false;

    return confirmed;
  }

  reset() {
    for (const tool of this.tools) {
      tool.manager.onDeactivate?.();
    }
    this.selectedTool = this.tools[0];
  }

  async activateTool(toolType: EditToolType, asset: AssetResponseDto, edits: AssetEditsCreateDto) {
    this.hasAppliedEdits = false;
    if (this.selectedTool?.type === toolType) {
      return;
    }

    this.currentAsset = asset;

    this.selectedTool?.manager.onDeactivate?.();
    const newTool = this.tools.find((t) => t.type === toolType);
    if (newTool) {
      this.selectedTool = newTool;
      await newTool.manager.onActivate?.(asset, edits.edits);
    }
  }

  cleanup() {
    for (const tool of this.tools) {
      tool.manager.onDeactivate?.();
    }
    this.currentAsset = null;
    this.selectedTool = null;
  }

  async resetAllChanges() {
    for (const tool of this.tools) {
      await tool.manager.resetAllChanges();
    }
  }

  async applyEdits(save: (id: string, edits: EditActions) => Promise<unknown>): Promise<boolean> {
    this.isApplyingEdits = true;

    const edits = this.tools.flatMap((tool) => tool.manager.edits);
    if (!this.currentAsset) {
      return false;
    }

    const assetId = this.currentAsset.id;
    const t = await getFormatter();

    try {
      // Setup the websocket listener before sending the edit request
      const timeout = this.currentAsset?.type === AssetTypeEnum.Video ? 30_000 : 10_000;
      const editCompleted = waitForWebsocketEvent('AssetEditReadyV2', (event) => event.asset.id === assetId, timeout);

      const tool = this.selectedTool?.manager;
      await (tool?.save ? tool.save(assetId) : save(assetId, edits));

      await editCompleted;

      const refreshedAsset = await getAssetInfo({ id: assetId });
      eventManager.emit('AssetUpdate', refreshedAsset);
      eventManager.emit('AssetEditsApplied', assetId);
      void queryClient.invalidateQueries({ queryKey: QueryKeys.assetOcr({ id: assetId }) });
      void queryClient.invalidateQueries({ queryKey: QueryKeys.faces({ id: assetId }) });

      toastManager.primary(t('editor_edits_applied_success'));
      this.hasAppliedEdits = true;

      return true;
    } catch {
      toastManager.danger(t('editor_edits_applied_error'));
      return false;
    } finally {
      this.isApplyingEdits = false;
    }
  }
}

export const editManager = new EditManager();
