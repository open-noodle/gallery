import { UUID_REGEX } from '#lib/constants.ts';
import { recapQuery } from '#lib/gallery/recap/recap.query.ts';
import { recapYear } from '#lib/gallery/recap/year-recap.ts';
import { queryClient } from '#lib/queries/client.ts';
import { searchMemoriesQuery } from '#lib/queries/memory.query.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

// The recap is a memory: once that is gone, or was never a recap, there is nothing to open.
export const load = (async ({ url, params }) => {
  await authenticate(url);
  const [memory] = UUID_REGEX.test(params.id)
    ? await queryClient.fetchQuery(searchMemoriesQuery({ id: params.id }))
    : [];
  const year = memory && recapYear(memory);
  if (year === undefined) {
    redirect(307, Route.memories());
  }

  const [recap, $t] = await Promise.all([queryClient.fetchQuery(recapQuery(year)), getFormatter()]);
  return { recap, memory, meta: { title: $t('recap_cover_year', { values: { year: String(year) } }) } };
}) satisfies PageLoad;
