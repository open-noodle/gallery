import { QueryParameter } from '#lib/constants.ts';
import { parseSearchTerms } from '#lib/gallery/search/parse-search-terms.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import type { SmartSearchDto } from '@immich/sdk';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  await authenticate(url);

  // Similar photos are shown in Photos: links saved from when they had their results here still work.
  const { queryAssetId } = parseSearchTerms<Partial<SmartSearchDto>>(url.searchParams.get(QueryParameter.QUERY) ?? '');
  if (queryAssetId) {
    redirect(307, Route.photos({ similar: queryAssetId }));
  }

  const $t = await getFormatter();

  return {
    meta: {
      title: $t('search'),
    },
  };
}) satisfies PageLoad;
