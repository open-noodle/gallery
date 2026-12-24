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
      canPublishLinks: false,
    });
    expect(spaceAuthority(members, 'stranger', false)).toEqual({
      member: undefined,
      role: undefined,
      managing: false,
      canPublishLinks: false,
    });
    expect(spaceAuthority(members, 'stranger', undefined).role).toBeUndefined();
  });

  it('gives a super-administrator the owner role while keeping their own membership', () => {
    expect(spaceAuthority(members, 'stranger', true)).toEqual({
      member: undefined,
      role: SharedSpaceRole.Owner,
      managing: true,
      canPublishLinks: false,
    });
    expect(spaceAuthority(members, 'viewer', true)).toEqual({
      member: members[1],
      role: SharedSpaceRole.Owner,
      managing: true,
      canPublishLinks: false,
    });
  });

  it('does not mark an owner as managing through super-administration', () => {
    expect(spaceAuthority(members, 'owner', true)).toEqual({
      member: members[0],
      role: SharedSpaceRole.Owner,
      managing: false,
      canPublishLinks: true,
    });
  });

  it('leaves share links to real owners and editors, whoever manages the Space', () => {
    const roles = [SharedSpaceRole.Owner, SharedSpaceRole.Editor, SharedSpaceRole.Viewer, undefined];
    for (const superAdministrator of [true, false]) {
      expect(
        roles.map((role) => spaceAuthority(role ? [member('me', role)] : [], 'me', superAdministrator).canPublishLinks),
      ).toEqual([true, true, false, false]);
    }
  });
});
