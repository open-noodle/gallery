import { PENDING_KEY, readKeyFromHash } from '#lib/gallery/supporter/supporter-amounts.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { browser } from '$app/environment';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  // A sign-in redirect keeps only the path, so a key in the fragment is kept for the page first.
  if (browser) {
    const key = readKeyFromHash(location.hash);
    if (key) {
      sessionStorage.setItem(PENDING_KEY, key);
    }
  }
  await authenticate(url);
  const $t = await getFormatter();
  return { meta: { title: $t('supporter_page_title') } };
}) satisfies PageLoad;
