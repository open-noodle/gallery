import { spaceAuthority } from '#lib/gallery/super-administration/space-authority.ts';
import { SharedSpaceRole, type SharedSpaceMemberResponseDto } from '@immich/sdk';

const member = (userId: string, role: SharedSpaceRole) => ({ userId, role }) as SharedSpaceMemberResponseDto;
const members = [member('owner', SharedSpaceRole.Owner), member('viewer', SharedSpaceRole.Viewer)];

describe('spaceAuthority', () => {
  it('follows the membership of anyone who is not a super-administrator', () => {
    expect(spaceAuthority(members, 'viewer', false)).toEqual({
      member: members[1],
      role: SharedSpaceRole.Viewer,
      managing: false,
    });
    expect(spaceAuthority(members, 'stranger', false)).toEqual({ member: undefined, role: undefined, managing: false });
    expect(spaceAuthority(members, 'stranger', undefined).role).toBeUndefined();
  });

  it('gives a super-administrator the owner role while keeping their own membership', () => {
    expect(spaceAuthority(members, 'stranger', true)).toEqual({
      member: undefined,
      role: SharedSpaceRole.Owner,
      managing: true,
    });
    expect(spaceAuthority(members, 'viewer', true)).toEqual({
      member: members[1],
      role: SharedSpaceRole.Owner,
      managing: true,
    });
  });

  it('does not mark an owner as managing through super-administration', () => {
    expect(spaceAuthority(members, 'owner', true)).toEqual({
      member: members[0],
      role: SharedSpaceRole.Owner,
      managing: false,
    });
  });
});
