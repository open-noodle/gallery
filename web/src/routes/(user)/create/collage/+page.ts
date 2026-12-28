import { loadPhotos, startCount } from '#lib/gallery/create/create-photos.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  await authenticate(url);
  const $t = await getFormatter();
  const photos = await loadPhotos(url.searchParams.get('ids')?.split(',').filter(Boolean) ?? []);

  return {
    photos,
    count: startCount(photos.length, Number(url.searchParams.get('count'))),
    title: url.searchParams.get('title') ?? '',
    meta: { title: $t('create_collage') },
  };
}) satisfies PageLoad;
