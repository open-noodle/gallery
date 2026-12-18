import { galleryShowsFutoBackups } from '#lib/gallery/futo-backups.ts';
import { Route } from '#lib/route.ts';
import { redirect } from '@sveltejs/kit';
import type { LayoutLoad } from './$types';

// gallery-fork: FUTO Backups is hidden (see futo-backups.ts); its pages send the admin to Maintenance, which holds the
// database backups. This also covers `/link?target=backups`, which redirects here.
export const load = (() => {
  if (!galleryShowsFutoBackups) {
    redirect(307, Route.systemMaintenance());
  }
}) satisfies LayoutLoad;
