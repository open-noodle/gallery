import { getFormatter } from '#lib/utils/i18n.ts';
import type { PageLoad } from './$types';

export const load = (async ({ parent }) => {
  await parent();
  const $t = await getFormatter();
  return { meta: { title: $t('super_administration.title') } };
}) satisfies PageLoad;
