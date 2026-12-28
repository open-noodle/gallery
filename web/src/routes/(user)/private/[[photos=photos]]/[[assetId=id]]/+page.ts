import { getPrivateModeQuery } from '#lib/gallery/private-mode/private-mode.query.ts';
import { queryClient } from '#lib/queries/client.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

// Private mode's "Show" page (web/src/lib/gallery/private-mode/PrivatePhotosPage.svelte). No PIN redirect: the page
// itself offers the unlock, and the server serves nothing private to a locked session. With private mode off, or on a
// server without it, there is nothing to show: the photos page instead.
export const load = (async ({ url }) => {
  await authenticate(url);

  const privateMode = await queryClient.query(getPrivateModeQuery()).catch(() => undefined);
  if (!privateMode?.enabled) {
    redirect(307, Route.photos());
  }

  const $t = await getFormatter();

  return {
    meta: {
      title: $t('private_photos'),
    },
  };
}) satisfies PageLoad;
