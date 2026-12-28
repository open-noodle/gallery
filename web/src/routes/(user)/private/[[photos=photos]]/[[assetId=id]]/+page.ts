import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import type { PageLoad } from './$types';

// Private mode's "Show" page (web/src/lib/gallery/private-mode/PrivatePhotosPage.svelte). No PIN redirect: the page
// itself offers the unlock, and the server serves nothing private to a locked session.
export const load = (async ({ url }) => {
  await authenticate(url);
  const $t = await getFormatter();

  return {
    meta: {
      title: $t('private_photos'),
    },
  };
}) satisfies PageLoad;
