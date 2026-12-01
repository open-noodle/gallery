import { createUrl } from '#lib/utils.ts';
import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
import type { FamilyMemberResponseDto, FamilyTreeProfile } from '@immich/sdk';

export const getProfileThumbnailUrl = (profile: FamilyTreeProfile) =>
  getGlobalPersonThumbnailUrl({ id: profile.id, primaryProfile: profile, updatedAt: profile.updatedAt });

export const getPortraitUrl = (treeId: string, memberId: string, version: string) =>
  createUrl(`/family-trees/${treeId}/members/${memberId}/portrait`, { v: version });

/** Uploaded portrait, else the face the viewer can see, else nothing. */
export const getMemberPictureUrl = (
  treeId: string,
  member: Pick<FamilyMemberResponseDto, 'id' | 'portraitVersion' | 'profile'>,
) => {
  if (member.portraitVersion) {
    return getPortraitUrl(treeId, member.id, member.portraitVersion);
  }
  return member.profile ? getProfileThumbnailUrl(member.profile) : undefined;
};
