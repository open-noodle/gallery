import { Mocked, vitest } from 'vitest';
import { AccessRepository } from 'src/repositories/access.repository.js';
import type { RepositoryInterface } from 'src/types.js';

type IAccessRepository = { [K in keyof AccessRepository]: RepositoryInterface<AccessRepository[K]> };

export type IAccessRepositoryMock = {
  [K in keyof IAccessRepository]: Mocked<IAccessRepository[K]>;
};

export const newAccessRepositoryMock = (): IAccessRepositoryMock => {
  return {
    activity: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkAlbumOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkCreateAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    clusterGroup: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkInviteAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    clusterGroupRequest: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkGroupAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    asset: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkAlbumAccess: vitest.fn().mockResolvedValue(new Set()),
      checkPartnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSharedLinkAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    assetFile: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    album: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSharedAlbumAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSharedLinkAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    authDevice: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    duplicate: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    memory: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    notification: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    person: {
      checkAccess: vitest.fn().mockResolvedValue(new Set()),
      checkFaceOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    partner: {
      checkUpdateAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    passkey: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    session: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    stack: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    timeline: {
      checkPartnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    tag: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    workflow: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    spaceAlbum: {
      checkSpaceLinkedAlbumAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSpaceLinkedAlbumReadAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    spaceAsset: {
      checkSpaceAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSpaceStackAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSpaceAccessForSpace: vitest.fn().mockResolvedValue(new Set()),
      checkSpaceEditAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    galleryPerson: {
      checkOwnerAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSharedSpaceAccess: vitest.fn().mockResolvedValue(new Set()),
      checkSharedSpaceEditAccess: vitest.fn().mockResolvedValue(new Set()),
      checkUnlockedThumbnailAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    sharedSpace: {
      checkMemberAccess: vitest.fn().mockResolvedValue(new Set()),
      checkTagAccess: vitest.fn().mockResolvedValue(new Set()),
    },

    assetPrivate: {
      isMarked: vitest.fn().mockResolvedValue(false),
      isAlbumPhotoFor: vitest.fn().mockResolvedValue(true),
      getLinkAssetIdsSeenBy: vitest.fn().mockResolvedValue(new Set()),
      getDeniedIds: vitest.fn().mockResolvedValue(new Set()),
      getPrivatePushRecipients: vitest
        .fn()
        .mockResolvedValue({ privateIds: new Set(), ownedIds: new Set(), sessionIds: [] }),
    },
  };
};
