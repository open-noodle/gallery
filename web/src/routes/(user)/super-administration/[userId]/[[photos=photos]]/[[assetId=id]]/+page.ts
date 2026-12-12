import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { getUser } from '@immich/sdk';
import type { PageLoad } from './$types';

export const load = (async ({ params, url }) => {
  await authenticate(url, { admin: true });

  const owner = await getUser({ id: params.userId });
  const $t = await getFormatter();

  return {
    owner,
    meta: {
      title: $t('super_administration.library_title', { values: { name: owner.name } }),
    },
  };
}) satisfies PageLoad;
