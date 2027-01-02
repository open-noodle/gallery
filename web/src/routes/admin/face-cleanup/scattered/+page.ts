import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { searchUsersAdmin } from '@immich/sdk';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  await authenticate(url, { admin: true });

  // The list itself can take a few seconds on a large library, so the page fetches it after rendering.
  const users = await searchUsersAdmin({ withDeleted: true });

  const $t = await getFormatter();

  return {
    users,
    meta: {
      title: $t('admin.face_cleanup_scattered'),
    },
  };
}) satisfies PageLoad;
