import { AuthDto } from 'src/dtos/auth.dto.js';
import { SharedSpaceRole } from 'src/enum.js';
import { privateViewer, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { sharedLinkPublisherRoles } from 'src/utils/shared-link-space-tether.js';

export type AlbumMetadataScope = {
  forUserId?: string;
  spaceId?: string;
  memberRole?: SharedSpaceRole[];
  /** Private mode: the viewer the count is for. Absent (a shared link, an internal caller) counts no private photo. */
  privateViewer?: PrivateViewer;
};

/** `{ privateViewer }` when the request has one, else nothing, so the scope stays as it was for everyone else. */
export const albumPrivateViewer = (auth: AuthDto): Pick<AlbumMetadataScope, 'privateViewer'> => {
  const viewer = privateViewer(auth);
  return viewer ? { privateViewer: viewer } : {};
};

/**
#1018: a shared link counts in the ONE space it was created from, and only while its creator may still publish
there, so the total matches what the link serves (checkSharedLinkAccess). A link with no space counts owner rows
only: passing the creator's id unscoped would count contributions from every space they belong to into a public
link's total.
*/
export const sharedLinkAlbumMetadataScope = (link: { userId: string; spaceId?: string | null }): AlbumMetadataScope =>
  link.spaceId ? { forUserId: link.userId, spaceId: link.spaceId, memberRole: sharedLinkPublisherRoles } : {};

/**
The scope AlbumService.getAll counts in: the caller's own rows plus the contributions (#764) live in a space they
belong to. A stock client syncs album_asset only, so its count leaves out space contributions. Private photos count
only for their unlocked owner.
*/
export const albumListMetadataScope = (auth: AuthDto): AlbumMetadataScope => ({
  forUserId: auth.stockClient ? undefined : auth.user.id,
  ...albumPrivateViewer(auth),
});

/**
The scope an album response's count and date range are computed in, so they match the grid the same
caller sees (see albumListMetadataScope and sharedLinkAlbumMetadataScope).
*/
export const albumMetadataScope = (auth: AuthDto): AlbumMetadataScope =>
  auth.sharedLink ? sharedLinkAlbumMetadataScope(auth.sharedLink) : albumListMetadataScope(auth);
