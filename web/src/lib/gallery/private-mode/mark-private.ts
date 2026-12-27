import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { isHttpError, updatePrivate, type AssetResponseDto } from '@immich/sdk';
import { toastManager } from '@immich/ui';

export type OnUndoPrivate = (assets: TimelineAsset[]) => void;

/**
Marks photos private or not private (`PUT /assets/private`). While unlocked they stay where they are and the badge
follows `privateMode.overrides`. Marking while locked takes them out of every view at once (the `AssetsDelete` event
the timelines, map and lists already follow), with an Undo that unmarks them again: the server lets a locked session
unmark what it marked in the last two minutes.
*/
export const setPrivate = async (
  assets: TimelineAsset[],
  isPrivate: boolean,
  { onUndo, onHidden }: { onUndo?: OnUndoPrivate; onHidden?: (ids: string[]) => void } = {},
) => {
  const $t = await getFormatter();
  const targets = assets.filter((asset) => privateMode.isPrivate(asset) !== isPrivate);
  const ids = targets.map(({ id }) => id);
  if (ids.length === 0) {
    return [];
  }

  try {
    await updatePrivate({ assetPrivateUpdateDto: { ids, isPrivate } });
  } catch (error) {
    handleError(error, $t('private_mode_error_mark'));
    return [];
  }

  for (const id of ids) {
    privateMode.overrides.set(id, isPrivate);
  }
  void privateMode.refresh();

  if (isPrivate && !privateMode.unlocked) {
    onHidden?.(ids);
    eventManager.emit('AssetsDelete', ids);
    toastManager.primary(
      {
        description: $t('private_mode_hidden_count', { values: { count: ids.length } }),
        button: (close) => ({
          label: $t('undo'),
          color: 'secondary',
          onclick: () => {
            close();
            void undoPrivate(targets, onUndo);
          },
        }),
      },
      { timeout: 5000 },
    );
    return ids;
  }

  toastManager.primary(
    isPrivate
      ? $t('private_mode_marked_private_count', { values: { count: ids.length } })
      : $t('private_mode_marked_not_private_count', { values: { count: ids.length } }),
  );
  return ids;
};

/** Undo of a mark made while locked. */
export const undoPrivate = async (assets: TimelineAsset[], onUndo?: OnUndoPrivate) => {
  const $t = await getFormatter();
  const ids = assets.map(({ id }) => id);
  try {
    await updatePrivate({ assetPrivateUpdateDto: { ids, isPrivate: false } });
  } catch (error) {
    // Past the server's grace period a locked session may no longer unmark.
    if (isHttpError(error) && error.status === 403) {
      toastManager.warning($t('private_mode_undo_expired'));
    } else {
      handleError(error, $t('private_mode_error_mark'));
    }
    return;
  }

  if (onUndo) {
    for (const id of ids) {
      privateMode.overrides.set(id, false);
    }
    onUndo(assets);
  } else {
    privateMode.reloadViews();
  }
  void privateMode.refresh();
};

/** The photo viewer's item: a mark while locked leaves the photo like "Move to locked folder" does. */
export const setAssetPrivate = async (asset: AssetResponseDto, timelineAsset: TimelineAsset, isPrivate: boolean) => {
  const leaves = isPrivate && !privateMode.unlocked;
  await setPrivate([timelineAsset], isPrivate, {
    onHidden: leaves ? () => assetViewerManager.emit('AssetLeave', { asset, reason: 'lock' }) : undefined,
  });
};
