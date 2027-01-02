import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { getAlbumPrivateCount } from '@immich/sdk';

/**
How many of the photos being shared are private, for the share notices (specs/2026-12-27-private-mode-design.md, "Web":
"N private photos in this album won't be shown on the link"). An album asks the server, which counts only the
caller's own private photos in it. A selection is counted here: a private photo is only selectable while unlocked,
and then the client knows it is private (the badge's `isPrivate`), from the selection or the open photo.
Zero while private mode is off (nothing can be private then), and on any error: the notice is a courtesy, and the
link leaves the photos out either way. Reads `privateMode.showControls` before its first await, so an effect that
calls it runs again once the state has loaded.
*/
export const privateShareCount = async ({ albumId, assetIds }: { albumId?: string; assetIds?: string[] }) => {
  privateMode.load();
  if (!privateMode.showControls) {
    return 0;
  }
  if (albumId) {
    try {
      const { privateCount } = await getAlbumPrivateCount({ id: albumId });
      return privateCount;
    } catch {
      return 0;
    }
  }
  if (!assetIds?.length) {
    return 0;
  }
  const known = new Map<string, { id: string; isPrivate?: boolean }>();
  for (const asset of assetMultiSelectManager.assets) {
    known.set(asset.id, asset);
  }
  const open = assetViewerManager.asset;
  if (open) {
    known.set(open.id, open);
  }
  return assetIds.filter((id) => privateMode.isPrivate(known.get(id) ?? { id })).length;
};
