import { loadPhotos, photosAndVideos } from '#lib/gallery/create/create-photos.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import type { PageLoad } from './$types';

export const load = (async ({ url }) => {
  await authenticate(url);
  const $t = await getFormatter();

  return {
    photos: await loadPhotos(url.searchParams.get('ids')?.split(',').filter(Boolean) ?? [], photosAndVideos),
    title: url.searchParams.get('title') ?? '',
    creationId: url.searchParams.get('creation') ?? undefined,
    meta: { title: $t('create_film') },
  };
}) satisfies PageLoad;
