import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { NEUTRAL_IMAGE_ADJUST, isSameImageAdjust } from '#lib/gallery/edit/image-adjust.ts';
import { editManager } from '#lib/managers/edit/edit-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getStackQuery } from '#lib/queries/stack.query.ts';
import { waitForWebsocketEvent } from '#lib/stores/websocket.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import {
  createAssetEditCopy,
  getAssetInfo,
  getStack,
  type AssetEditCopyResponseDto,
  type AssetResponseDto,
} from '@immich/sdk';
import { toastManager } from '@immich/ui';

/** Shows the copy in the original's stack once it has a thumbnail to show; until then both views would be broken. */
const showInStack = async (original: AssetResponseDto, { id, stackId }: AssetEditCopyResponseDto) => {
  if (!stackId) {
    return;
  }
  // A copy that was there already is not uploaded again, and a slow server may take longer: show it all the same.
  await waitForWebsocketEvent('on_upload_success', (asset) => asset.id === id).catch(() => {});

  const stack = await getStack({ id: stackId });
  queryClient.setQueryData(getStackQuery(stackId).queryKey, stack);
  eventManager.emit(original.stack ? 'StackUpdate' : 'StackCreate', stack);
  eventManager.emit('AssetUpdate', await getAssetInfo({ id: original.id }));
};

/** Saves what the editor shows as a new photo. The photo in the editor and its own edits stay as they are. */
export const saveEditCopy = async (asset: AssetResponseDto): Promise<boolean> => {
  const t = await getFormatter();
  const { edits } = editManager.selectedTool!.manager;
  const adjust = { ...imageAdjustManager.current };

  let copy: AssetEditCopyResponseDto;
  try {
    const markup = await imageAdjustManager.drawMarkup();
    copy = await createAssetEditCopy({
      id: asset.id,
      assetEditCopyDto: {
        edits: edits.length > 0 ? edits : undefined,
        adjust: isSameImageAdjust(adjust, NEUTRAL_IMAGE_ADJUST) ? undefined : adjust,
        markup,
      },
    });
  } catch (error) {
    console.error('Failed to save a copy', error);
    toastManager.danger(t('editor_save_copy_error'));
    return false;
  }

  toastManager.primary(t(copy.stackId ? 'editor_save_copy_stacked' : 'editor_save_copy_success'));
  showInStack(asset, copy).catch((error) => console.error('Failed to show the copy in its stack', error));
  return true;
};
