import type { FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { getCameraName } from '#lib/utils/camera-utils.ts';
import { buildContextualMapUrl } from '#lib/utils/filter-target.ts';
import { AlbumUserRole, type AlbumResponseDto, type AssetResponseDto } from '@immich/sdk';
import { goto } from '$app/navigation';
import { page } from '$app/state';

export type ValueFilter = { value: string; patch: Partial<FilterState> };

// R9/E6/E7 — a value that is empty or whitespace-only trims to nothing (filter-url.ts's
// setTrimmed), so it gets no affordance: the click would close the viewer and apply no filter.
const valueFilter = (value: string, patch: Partial<FilterState>): ValueFilter | undefined =>
  value ? { value, patch } : undefined;

/**
The filename WITHOUT its extension — that is what surfaces a RAW/JPEG pair (IMG_1234.CR3 +
IMG_1234.jpg) and edited variants of the same shot, which is the whole point of the filter.

Only the LAST dot is an extension separator (`my.photo.v2.jpg` → `my.photo.v2`), and a
leading-dot name (`.jpg`) has an EMPTY basename, so no affordance.
*/
export const filenameFilter = ({ originalFileName }: AssetResponseDto) => {
  const lastDot = originalFileName.lastIndexOf('.');
  const basename = (lastDot === -1 ? originalFileName : originalFileName.slice(0, lastDot)).trim();
  return valueFilter(basename, { originalFileName: basename });
};

export const cameraFilter = ({ exifInfo }: AssetResponseDto) =>
  // Labelled like the panel shows the camera (upstream's getCameraName drops a make the model repeats).
  valueFilter(getCameraName(exifInfo?.make, exifInfo?.model), {
    make: exifInfo?.make ?? undefined,
    model: exifInfo?.model ?? undefined,
  });

export const lensFilter = ({ exifInfo }: AssetResponseDto) =>
  valueFilter(exifInfo?.lensModel?.trim() ?? '', { lensModel: exifInfo?.lensModel ?? undefined });

/** Offered even for an empty name: the owner id is the filter, not the name. */
export const ownerFilter = ({ owner }: AssetResponseDto): ValueFilter | undefined =>
  owner && { value: owner.name ?? '', patch: { ownerId: owner.id } };

/**
#874: upstream shows "Shared by", and with it the owner filter, only when the album has members
besides its owner (`albumUsers.length > 1`). A space album can hold several people's photos with
no album members at all: its contributors are space members, and a reader who reaches it only
through the space gets `albumUsers` cut down to the owner (security-8). There, a photo owned by
someone other than the album owner proves the album spans more than one owner, and
`contributorCounts` (sent to viewers with direct access) says the same. A shared link sends no
`albumUsers`, so it never qualifies.

Only a space album qualifies: the album owner sees it through `sharedSpaceLinks` (sent to the owner
only), and anyone else reached it through a space, since they are not in `albumUsers`. An ordinary
album with no other members keeps upstream's rule and shows no row, even for a photo a former member
left in it.
*/
const isSpaceAlbum = (album: AlbumResponseDto) => {
  if ((album.sharedSpaceLinks?.length ?? 0) > 0) {
    return true;
  }
  const viewerIsMember =
    authManager.authenticated && album.albumUsers.some(({ user }) => user.id === authManager.user.id);
  return authManager.authenticated && !viewerIsMember;
};

export const showsSpaceAlbumOwnerRow = (album: AlbumResponseDto | null | undefined, asset: AssetResponseDto) => {
  if (!album || !asset.owner || album.albumUsers.length !== 1 || !isSpaceAlbum(album)) {
    return false;
  }
  const albumOwner = album.albumUsers.find(({ role }) => role === AlbumUserRole.Owner) ?? album.albumUsers[0];
  return asset.owner.id !== albumOwner.user.id || (album.contributorCounts?.length ?? 0) > 1;
};

/**
#767 class — the embedded map's "open in map view" control used to call Route.map({...latlng})
directly, dropping the Space scope AND every active filter (and it would have landed an album
viewer on the global map). It reuses buildContextualMapUrl now, exactly like the location row's
pin: undefined (→ no control at all) on an album, which has no map URL to be honest with, and on
a shared link.
*/
export const getOpenInMapView = (point: { lat: number; lng: number }) => {
  const url = authManager.isSharedLink ? null : buildContextualMapUrl(new URL(page.url.href), { ...point, zoom: 12.5 });
  return url ? () => goto(url) : undefined;
};
