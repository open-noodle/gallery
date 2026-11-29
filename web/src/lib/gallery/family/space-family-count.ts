import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { getFamilyTreeSpaceCount } from '@immich/sdk';

/**
How many family trees a space has, for its tab. Fetched on its own: the space layout sends any 403 or 404 of its
Promise.all back to the space list, which a family request must never cause.
*/
export const loadSpaceFamilyCount = async (spaceId: string): Promise<number> => {
  if (!featureFlagsManager.valueOrUndefined?.familyTrees) {
    return 0;
  }
  try {
    const { count } = await getFamilyTreeSpaceCount({ spaceId });
    return count;
  } catch {
    return 0;
  }
};
