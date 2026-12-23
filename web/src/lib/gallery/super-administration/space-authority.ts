import { SharedSpaceRole, type SharedSpaceMemberResponseDto } from '@immich/sdk';

export type SpaceAuthority = {
  /** The caller's own membership, which still drives their personal Space settings (timeline, leaving). */
  member: SharedSpaceMemberResponseDto | undefined;
  /** The role that decides which management controls show. */
  role: SharedSpaceRole | undefined;
  /** True when that role comes from super-administration rather than the caller's membership. */
  managing: boolean;
  /**
  Whether the caller may publish a share link from the Space. The server asks for a real Owner or Editor membership,
  which super-administration does not stand in for.
  */
  canPublishLinks: boolean;
};

/**
The caller's authority in a Space. A super-administrator manages any Space as its owner without joining it; the server
checks every request again, so a stale or missing status only hides controls.
*/
export const spaceAuthority = (
  members: SharedSpaceMemberResponseDto[],
  userId: string,
  superAdministrator: boolean | undefined,
): SpaceAuthority => {
  const member = members.find((m) => m.userId === userId);
  const managing = !!superAdministrator && member?.role !== SharedSpaceRole.Owner;
  const canPublishLinks = member?.role === SharedSpaceRole.Owner || member?.role === SharedSpaceRole.Editor;
  return { member, role: managing ? SharedSpaceRole.Owner : member?.role, managing, canPublishLinks };
};
