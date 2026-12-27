import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
import { getAuthStatusQuery } from '#lib/queries/auth.query.ts';
import { queryClient } from '#lib/queries/client.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  await authenticate(url);

  // Gallery: the locked folder is its owner's alone, so a login of the library is not asked for a PIN code.
  await libraryPeopleManager.loaded;
  if (libraryPeopleManager.isLogin) {
    redirect(307, Route.photos());
  }

  const { isElevated, pinCode } = await queryClient.query(getAuthStatusQuery());
  if (!isElevated || !pinCode) {
    redirect(307, Route.pinPrompt({ continue: url.pathname + url.search }));
  }

  const $t = await getFormatter();

  return {
    meta: {
      title: $t('locked_folder'),
    },
  };
}) satisfies PageLoad;
