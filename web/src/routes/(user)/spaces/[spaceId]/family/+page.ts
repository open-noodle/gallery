import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFamilyTrees } from '@immich/sdk';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

export const load = (async ({ url, params, parent }) => {
  await authenticate(url);
  await parent();
  if (!featureFlagsManager.value.familyTrees) {
    redirect(307, `/spaces/${params.spaceId}`);
  }
  return { trees: await getFamilyTrees({ spaceId: params.spaceId }) };
}) satisfies PageLoad;
