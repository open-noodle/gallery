import { UnauthorizedException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { Permission } from 'src/enum.js';
import { checkAccess, requireElevatedPermission } from 'src/utils/access.js';
import { newAccessRepositoryMock } from 'test/repositories/access.repository.mock.js';
import { newUuid } from 'test/small.factory.js';

// eslint-disable-next-line unicorn/no-unnecessary-parameters
const makeAuth = (userId?: string): AuthDto => ({
  user: {
    id: userId ?? newUuid(),
    isAdmin: false,
    name: 'test',
    email: 'test@test.com',
    quotaUsageInBytes: 0,
    quotaSizeInBytes: null,
  },
});

describe('requireElevatedPermission', () => {
  it('should throw UnauthorizedException when session has no elevated permission', () => {
    const auth: AuthDto = {
      user: {
        id: newUuid(),
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
      session: { id: newUuid(), hasElevatedPermission: false, explicit: true },
    };

    expect(() => requireElevatedPermission(auth)).toThrow(UnauthorizedException);
    expect(() => requireElevatedPermission(auth)).toThrow('Elevated permission is required');
  });

  it('should throw UnauthorizedException when session is undefined', () => {
    const auth: AuthDto = {
      user: {
        id: newUuid(),
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
    };

    expect(() => requireElevatedPermission(auth)).toThrow(UnauthorizedException);
  });

  it('should not throw when session has elevated permission', () => {
    const auth: AuthDto = {
      user: {
        id: newUuid(),
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
      session: { id: newUuid(), hasElevatedPermission: true, explicit: true },
    };

    expect(() => requireElevatedPermission(auth)).not.toThrow();
  });
});

describe('checkOtherAccess SharedSpaceRead', () => {
  it('should check member access for SharedSpaceRead', async () => {
    const accessMock = newAccessRepositoryMock();
    const userId = newUuid();
    const spaceId = newUuid();
    const auth: AuthDto = {
      user: {
        id: userId,
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
    };

    accessMock.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));

    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.SharedSpaceRead,
      ids: new Set([spaceId]),
    });

    expect(result).toEqual(new Set([spaceId]));
    expect(accessMock.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(userId, new Set([spaceId]));
  });

  it('should return an empty set when user is not a member', async () => {
    const accessMock = newAccessRepositoryMock();
    const userId = newUuid();
    const spaceId = newUuid();
    const auth: AuthDto = {
      user: {
        id: userId,
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
    };

    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.SharedSpaceRead,
      ids: new Set([spaceId]),
    });

    expect(result).toEqual(new Set());
    expect(accessMock.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(userId, new Set([spaceId]));
  });
});

describe('space asset access via checkOtherAccess', () => {
  describe('AssetRead', () => {
    it('should grant access when asset is in a space the user is a member of', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set([assetId]));
    });

    it('should deny access when asset is not in any space the user belongs to', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });

    it('should not call checkSpaceAccess when owner access already granted', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));

      await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([assetId]),
      });

      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set());
    });

    it('should not call checkSpaceAccess when album access already granted', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.asset.checkAlbumAccess.mockResolvedValue(new Set([assetId]));

      await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([assetId]),
      });

      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set());
    });

    it('should not call checkSpaceAccess when partner access already granted', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.asset.checkPartnerAccess.mockResolvedValue(new Set([assetId]));

      await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([assetId]),
      });

      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set());
    });

    it('should check space access for assets not covered by owner/album/partner', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const ownedAsset = newUuid();
      const spaceAsset = newUuid();

      accessMock.asset.checkOwnerAccess.mockResolvedValue(new Set([ownedAsset]));
      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([spaceAsset]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetRead,
        ids: new Set([ownedAsset, spaceAsset]),
      });

      expect(result).toEqual(new Set([ownedAsset, spaceAsset]));
      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set([spaceAsset]));
    });
  });

  describe('AssetView', () => {
    it('should grant access when asset is in a space the user is a member of', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetView,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set([assetId]));
    });

    it('should deny access when asset is not in any space the user belongs to', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetView,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });

    it('should grant view access to a live photo motion video via space membership', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const livePhotoVideoId = newUuid();

      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([livePhotoVideoId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetView,
        ids: new Set([livePhotoVideoId]),
      });

      expect(result).toEqual(new Set([livePhotoVideoId]));
      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set([livePhotoVideoId]));
    });
  });

  describe('AssetDownload', () => {
    it('should grant access when asset is in a space the user is a member of', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetDownload,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set([assetId]));
    });

    it('should deny access when asset is not in any space the user belongs to', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetDownload,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });

    it('should grant download access to a live photo motion video via space membership', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const livePhotoVideoId = newUuid();

      accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([livePhotoVideoId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetDownload,
        ids: new Set([livePhotoVideoId]),
      });

      expect(result).toEqual(new Set([livePhotoVideoId]));
      expect(accessMock.spaceAsset.checkSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set([livePhotoVideoId]));
    });
  });

  describe('AssetUpdate (owner-only, space should NOT grant)', () => {
    it('should not grant update access via space membership', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();
      accessMock.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set([assetId]));

      // Immich's meaning: owner only. Space editors are granted at the call site (requireAssetEditAccess).
      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetUpdate,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });
  });

  describe('AssetDelete (owner-only, space should NOT grant)', () => {
    it('should not grant delete access via space membership', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetDelete,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });
  });

  describe('AssetShare (space should NOT grant)', () => {
    it('should not grant share access via space membership', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const assetId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.AssetShare,
        ids: new Set([assetId]),
      });

      expect(result).toEqual(new Set());
    });
  });
});

describe('library-linked space asset access', () => {
  it('should grant AssetRead access when asset is in a library linked to a space the user is a member of', async () => {
    const accessMock = newAccessRepositoryMock();
    const auth = makeAuth();
    const assetId = newUuid();

    accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.AssetRead,
      ids: new Set([assetId]),
    });

    expect(result).toEqual(new Set([assetId]));
  });

  it('should grant AssetView access for library-linked assets', async () => {
    const accessMock = newAccessRepositoryMock();
    const auth = makeAuth();
    const assetId = newUuid();

    accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.AssetView,
      ids: new Set([assetId]),
    });

    expect(result).toEqual(new Set([assetId]));
  });

  it('should grant AssetDownload access for library-linked assets', async () => {
    const accessMock = newAccessRepositoryMock();
    const auth = makeAuth();
    const assetId = newUuid();

    accessMock.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([assetId]));

    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.AssetDownload,
      ids: new Set([assetId]),
    });

    expect(result).toEqual(new Set([assetId]));
  });
});

describe('space person access via checkOtherAccess', () => {
  describe('PersonRead', () => {
    it('should grant access when the person is visible through a shared space', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const personId = newUuid();

      accessMock.galleryPerson.checkSharedSpaceAccess.mockResolvedValue(new Set([personId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.PersonRead,
        ids: new Set([personId]),
      });

      expect(result).toEqual(new Set([personId]));
      expect(accessMock.galleryPerson.checkSharedSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set([personId]));
    });

    it('should not consult shared-space access when owner access is already granted', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const personId = newUuid();

      accessMock.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set([personId]));

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.PersonRead,
        ids: new Set([personId]),
      });

      expect(result).toEqual(new Set([personId]));
      expect(accessMock.galleryPerson.checkSharedSpaceAccess).toHaveBeenCalledWith(auth.user.id, new Set());
    });

    it('should deny access when the user is neither owner nor shared-space member', async () => {
      const accessMock = newAccessRepositoryMock();
      const auth = makeAuth();
      const personId = newUuid();

      const result = await checkAccess(accessMock as any, {
        auth,
        permission: Permission.PersonRead,
        ids: new Set([personId]),
      });

      expect(result).toEqual(new Set());
    });
  });

  describe('PersonUpdate / PersonDelete / PersonMerge (owner-only, space should NOT grant)', () => {
    for (const permission of [Permission.PersonUpdate, Permission.PersonDelete, Permission.PersonMerge]) {
      it(`should not grant ${permission} via shared-space membership`, async () => {
        const accessMock = newAccessRepositoryMock();
        const auth = makeAuth();
        const personId = newUuid();

        accessMock.galleryPerson.checkSharedSpaceAccess.mockResolvedValue(new Set([personId]));

        const result = await checkAccess(accessMock as any, {
          auth,
          permission,
          ids: new Set([personId]),
        });

        expect(result).toEqual(new Set());
        expect(accessMock.galleryPerson.checkSharedSpaceAccess).not.toHaveBeenCalled();
      });
    }
  });
});

describe('checkOtherAccess default case', () => {
  it('should return an empty set for an unhandled permission', async () => {
    const accessMock = newAccessRepositoryMock();
    const auth: AuthDto = {
      user: {
        id: newUuid(),
        isAdmin: false,
        name: 'test',
        email: 'test@test.com',
        quotaUsageInBytes: 0,
        quotaSizeInBytes: null,
      },
    };

    // Use a permission value that is not handled in the switch statement
    // Permission.All is not handled in checkOtherAccess and should fall through to default
    const result = await checkAccess(accessMock as any, {
      auth,
      permission: Permission.All,
      ids: new Set([newUuid()]),
    });

    expect(result).toEqual(new Set());
  });
});
