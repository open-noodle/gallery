import { loadFamilyTree } from '#lib/gallery/family/load.ts';
import { Route } from '#lib/route.ts';
import type { PageLoad } from './$types';

export const load = (async ({ url, params, parent }) => {
  return loadFamilyTree({ url, parent, id: params.treeId, backTo: Route.familyTrees() });
}) satisfies PageLoad;
