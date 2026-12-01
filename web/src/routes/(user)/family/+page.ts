import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { getFamilyTrees } from '@immich/sdk';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

export const load = (async ({ url, parent }) => {
  await authenticate(url);
  await parent();
  if (!featureFlagsManager.value.familyTrees) {
    redirect(307, Route.photos());
  }
  const trees = await getFamilyTrees({});
  const $t = await getFormatter();
  return { trees, meta: { title: $t('family_trees') } };
}) satisfies PageLoad;
