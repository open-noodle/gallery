import {
  isHiddenFromMyTimeline,
  type PickerCollection,
} from '#lib/components/shared-components/collection-selection/collection-selection-utils.ts';
import { addAssetsToAlbumWithOutcome } from '#lib/gallery/album/album-add.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { addAssetsToSpace } from '#lib/services/space.service.ts';

/** Ids per request. A folder can hold more than one request may carry (a space add takes 50,000, a body 10 MB). */
export const FOLDER_ADD_BATCH_SIZE = 10_000;

/** What happened to the photos of a folder at one destination; the four counts add up to the folder's total. */
export type FolderAddOutcome = {
  collection: PickerCollection;
  added: number;
  alreadyThere: number;
  /** Turned down by the server's sharing rules. */
  refused: number;
  /** In a request that failed. */
  failed: number;
};

const batches = (ids: string[]) =>
  Array.from({ length: Math.ceil(ids.length / FOLDER_ADD_BATCH_SIZE) }, (_, index) =>
    ids.slice(index * FOLDER_ADD_BATCH_SIZE, (index + 1) * FOLDER_ADD_BATCH_SIZE),
  );

const addToAlbum = async (collection: PickerCollection, assetIds: string[]): Promise<FolderAddOutcome> => {
  const outcome: FolderAddOutcome = { collection, added: 0, alreadyThere: 0, refused: 0, failed: 0 };
  for (const ids of batches(assetIds)) {
    const { ok, addedIds, deniedIds } = await addAssetsToAlbumWithOutcome(collection.id, ids, { notify: false });
    if (!ok) {
      // The error was shown; the next batches would most likely fail the same way.
      outcome.failed = assetIds.length - outcome.added - outcome.alreadyThere - outcome.refused;
      break;
    }
    outcome.added += addedIds.length;
    outcome.refused += deniedIds.length;
    outcome.alreadyThere += ids.length - addedIds.length - deniedIds.length;
  }
  return outcome;
};

const addToSpace = async (
  collection: PickerCollection & { kind: 'space' },
  assetIds: string[],
  shareableIds: string[],
): Promise<FolderAddOutcome> => {
  const refused = assetIds.length - shareableIds.length;
  const outcome: FolderAddOutcome = { collection, added: 0, alreadyThere: 0, refused, failed: 0 };
  const hiddenFromMyTimeline = isHiddenFromMyTimeline(collection.space, authManager.user?.id ?? null);
  for (const ids of batches(shareableIds)) {
    // A space add does not say which photos were already there: they count as added.
    if (!(await addAssetsToSpace(collection.id, ids, { notify: false, hiddenFromMyTimeline }))) {
      outcome.failed = shareableIds.length - outcome.added;
      break;
    }
    outcome.added += ids.length;
  }
  return outcome;
};

/**
Add the photos of a folder to each destination and account for every one of them. A space rejects a whole request that
names one photo the caller may not share, so it gets `spaceAssetIds` only; an album gets them all, because its
endpoint answers photo by photo and takes other members' photos when it is linked to a space that shows them.
*/
export const addFolderToCollections = async (
  collections: PickerCollection[],
  assetIds: string[],
  spaceAssetIds: string[],
): Promise<FolderAddOutcome[]> => {
  const outcomes: FolderAddOutcome[] = [];
  for (const collection of collections) {
    outcomes.push(
      collection.kind === 'space'
        ? await addToSpace(collection, assetIds, spaceAssetIds)
        : await addToAlbum(collection, assetIds),
    );
  }
  return outcomes;
};
