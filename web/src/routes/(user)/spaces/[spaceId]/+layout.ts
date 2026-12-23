import { loadSpaceFamilyCount } from '#lib/gallery/family/space-family-count.ts';
import { Route } from '#lib/route.ts';
import { authenticate } from '#lib/utils/auth.ts';
import { getMembers, getSharedSpaceAlbums, getSpace } from '@immich/sdk';
import { redirect } from '@sveltejs/kit';
import type { LayoutLoad } from './$types';

export const load = (async ({ url, params, parent }) => {
  await authenticate(url);
  try {
    const [space, members, linkedAlbums] = await Promise.all([
      getSpace({ id: params.spaceId }),
      getMembers({ id: params.spaceId }),
      getSharedSpaceAlbums({ id: params.spaceId }),
    ]);
    // The feature flags are loaded by the root layout. This never rejects, so it cannot reach the redirect below.
    await parent();
    const familyTreeCount = await loadSpaceFamilyCount(params.spaceId);
    return { space, members, linkedAlbums, familyTreeCount, meta: { title: space.name } };
  } catch (error) {
    // Space deleted or access revoked mid-session → return to the spaces list rather than erroring.
    const status = (error as { status?: number })?.status;
    if (status === 403 || status === 404) {
      redirect(302, Route.spaces());
    }
    throw error;
  }
}) satisfies LayoutLoad;
