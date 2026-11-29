import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFamilyTree, isHttpError } from '@immich/sdk';
import { redirect } from '@sveltejs/kit';

/** Loads a tree for its page. Someone who can no longer open it goes back to the list. */
export const loadFamilyTree = async (input: {
  url: URL;
  parent: () => Promise<unknown>;
  id: string;
  backTo: string;
}) => {
  await authenticate(input.url);
  await input.parent();
  if (!featureFlagsManager.value.familyTrees) {
    redirect(307, '/photos');
  }
  try {
    const tree = await getFamilyTree({ id: input.id });
    return { tree, meta: { title: tree.name } };
  } catch (error) {
    if (isHttpError(error) && (error.status === 404 || error.status === 403)) {
      redirect(307, input.backTo);
    }
    throw error;
  }
};
