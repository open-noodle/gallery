import { recapQuery } from '#lib/gallery/recap/recap.query.ts';
import { queryClient } from '#lib/queries/client.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { error } from '@sveltejs/kit';
import type { PageLoad } from './$types';

export const load = (async ({ url, params }) => {
  await authenticate(url);
  if (params.recap !== 'all-time' && !/^\d{4}$/.test(params.recap)) {
    error(404);
  }
  const year = params.recap === 'all-time' ? null : Number(params.recap);
  const [recap, $t] = await Promise.all([queryClient.fetchQuery(recapQuery(year)), getFormatter()]);

  return {
    recap,
    meta: {
      title: year === null ? $t('recap_all_time') : $t('recap_cover_year', { values: { year } }),
    },
  };
}) satisfies PageLoad;
