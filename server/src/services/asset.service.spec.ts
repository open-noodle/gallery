import { BadRequestException, ForbiddenException, UnauthorizedException } from '@nestjs/common';
import { DateTime } from 'luxon';
import path from 'node:path';
import { Readable } from 'node:stream';
import { type AssetResponseDto, mapAsset } from 'src/dtos/asset-response.dto.js';
import { AssetJobName, AssetStatsResponseDto } from 'src/dtos/asset.dto.js';
import { AssetEditAction, AssetEditsCreateDto } from 'src/dtos/editing.dto.js';
import {
  AssetFileType,
  AssetMetadataKey,
  AssetStatus,
  AssetType,
  AssetVisibility,
  JobName,
  JobStatus,
  SharedSpaceActivityType,
} from 'src/enum.js';
import { AssetStats } from 'src/repositories/asset.repository.js';
import { Resource } from 'src/resource-paths.js';
import { AssetService } from 'src/services/asset.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { getForAsset, getForAssetDeletion } from 'test/mappers.js';
import { factory, newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, makeStream, newTestService } from 'test/utils.js';

const stats: AssetStats = {
  [AssetType.Image]: 10,
  [AssetType.Video]: 23,
  [AssetType.Audio]: 0,
  [AssetType.Other]: 0,
};

const statResponse: AssetStatsResponseDto = {
  images: 10,
  videos: 23,
  total: 33,
};

const visibilityPaths = [
  Resource.albums(),
  Resource.duplicates(),
  Resource.mapMarkers(),
  Resource.memories(),
  Resource.people(),
  Resource.search(),
  Resource.view(),
];

describe(AssetService.name, () => {
  let sut: AssetService;
  let mocks: ServiceMocks;

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetService));

    // handleAssetDeletion now captures affected shared-space people before delete
    // (faces F5); default to empty so unrelated deletion tests don't break.
    mocks.sharedSpace.getSpacePersonsForAsset.mockResolvedValue([]);

    // updateAll now purges/re-adds direct space assets on visibility flip
    // (Slice 4.B); default to no-op so unrelated update tests don't break.
    mocks.sharedSpace.emitDirectAssetVisibilityPurge.mockResolvedValue(void 0);
    mocks.sharedSpace.emitDirectAssetVisibilityRestore.mockResolvedValue(void 0);
    // Slice 1: album-path purge/restore (album_asset row retained on Hidden).
    mocks.sharedSpace.emitAlbumAssetVisibilityPurge.mockResolvedValue(void 0);
    mocks.sharedSpace.emitAlbumAssetVisibilityRestore.mockResolvedValue(void 0);
    // Slice 2: library-path purge. The asset ROW restore is automatic via asset.updateId bump; L4 adds a
    // dedicated EXIF-restore emit (asset_exif.updateId is untouched by a visibility flip).
    mocks.sharedSpace.emitLibraryAssetVisibilityPurge.mockResolvedValue(void 0);
    mocks.sharedSpace.emitLibraryAssetVisibilityRestore.mockResolvedValue(void 0);

    // #763: update/updateAll now reroute the deprecated `isFavorite` alias through
    // AssetFavoriteRepository instead of writing the asset column directly; default to a no-op so
    // unrelated update/updateAll tests that merely pass isFavorite through a fixture don't break.
    mocks.assetFavorite.addAll.mockResolvedValue(void 0);
    mocks.assetFavorite.removeAll.mockResolvedValue(void 0);
  });

  describe('getStatistics', () => {
    it('should get the statistics for a user, excluding archived assets', async () => {
      const auth = AuthFactory.create();
      mocks.asset.getStatistics.mockResolvedValue(stats);
      await expect(sut.getStatistics(auth, { visibility: AssetVisibility.Timeline })).resolves.toEqual(statResponse);
      expect(mocks.asset.getStatistics).toHaveBeenCalledWith(auth.user.id, { visibility: AssetVisibility.Timeline });
    });

    it('should get the statistics for a user for archived assets', async () => {
      const auth = AuthFactory.create();
      mocks.asset.getStatistics.mockResolvedValue(stats);
      await expect(sut.getStatistics(auth, { visibility: AssetVisibility.Archive })).resolves.toEqual(statResponse);
      expect(mocks.asset.getStatistics).toHaveBeenCalledWith(auth.user.id, {
        visibility: AssetVisibility.Archive,
      });
    });

    it('should get the statistics for a user for favorite assets', async () => {
      const auth = AuthFactory.create();
      mocks.asset.getStatistics.mockResolvedValue(stats);
      await expect(sut.getStatistics(auth, { isFavorite: true })).resolves.toEqual(statResponse);
      expect(mocks.asset.getStatistics).toHaveBeenCalledWith(auth.user.id, { isFavorite: true });
    });

    it('should get the statistics for a user for all assets', async () => {
      const auth = AuthFactory.create();
      mocks.asset.getStatistics.mockResolvedValue(stats);
      await expect(sut.getStatistics(auth, {})).resolves.toEqual(statResponse);
      expect(mocks.asset.getStatistics).toHaveBeenCalledWith(auth.user.id, {});
    });

    it('should require elevated permission for locked assets', async () => {
      const auth = factory.auth({ user: {} });

      await expect(sut.getStatistics(auth, { visibility: AssetVisibility.Locked })).rejects.toBeInstanceOf(
        UnauthorizedException,
      );

      expect(mocks.asset.getStatistics).not.toHaveBeenCalled();
    });
  });

  describe('get', () => {
    it('should allow owner access', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      await sut.get(authStub.admin, asset.id);

      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith(
        authStub.admin.user.id,
        new Set([asset.id]),
        undefined,
      );
    });

    it('should allow shared link access', async () => {
      const asset = AssetFactory.from()
        .owner()
        .face({}, (face) => face.person())
        .build();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      const result = await sut.get(authStub.adminSharedLink, asset.id);

      expect(result).toMatchObject({ id: asset.id, hasMetadata: true, people: [], owner: undefined });
      expect(mocks.access.asset.checkSharedLinkAccess).toHaveBeenCalledWith(
        authStub.adminSharedLink.sharedLink?.id,
        new Set([asset.id]),
      );
    });

    // #763: a shared-link session's auth.user is the link owner — their favorites must not leak.
    it('does not project the link owner favorite for a shared link session (#763)', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      await sut.get(authStub.adminSharedLink, asset.id);

      expect(mocks.asset.getById).toHaveBeenCalledWith(asset.id, expect.anything(), undefined);
    });

    it('should strip metadata for shared link if exif is disabled', async () => {
      const asset = AssetFactory.from().exif({ description: 'foo' }).build();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      const result = await sut.get(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink!, showExif: false } },
        asset.id,
      );

      expect(result).toEqual(expect.objectContaining({ hasMetadata: false }));
      expect(result).not.toHaveProperty('exifInfo');
      expect(mocks.access.asset.checkSharedLinkAccess).toHaveBeenCalledWith(
        authStub.adminSharedLink.sharedLink?.id,
        new Set([asset.id]),
      );
    });

    it('should delete owner from response for shared link with showExif', async () => {
      const asset = AssetFactory.from().exif({ description: 'foo' }).build();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);

      const result = await sut.get(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink!, showExif: true } },
        asset.id,
      );

      expect(result).not.toHaveProperty('owner');
    });

    it('should clear people for non-owner access', async () => {
      const asset = AssetFactory.from().exif().build();
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect(result).toHaveProperty('people', []);
    });

    it('should allow partner sharing access', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      await sut.get(authStub.admin, asset.id);

      expect(mocks.access.asset.checkPartnerAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set([asset.id]));
    });

    it('should allow shared album access', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      await sut.get(authStub.admin, asset.id);

      expect(mocks.access.asset.checkAlbumAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set([asset.id]));
    });

    it('should allow shared space access', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      await sut.get(authStub.admin, asset.id);

      expect(mocks.access.asset.checkSpaceAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set([asset.id]));
    });

    it('should keep people for space member with spaceId', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'space-person-1', isHidden: false }]]),
      );

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect(result).toHaveProperty('people');
      expect((result as any).people.length).toBeGreaterThan(0);
      expect((result as any).people[0].spacePersonId).toBe('space-person-1');
    });

    it('should expose space person fields for people in explicit space context', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) =>
          f.person({
            personGroupId: 'person-1',
            name: 'Global Person',
            thumbnailPath: '/global-person-thumb.jpg',
            birthDate: '1980-01-01' as any,
          }),
        )
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([
          [
            'person-1',
            {
              id: 'space-person-1',
              isHidden: false,
              name: 'Space Person',
              birthDate: '1990-02-03',
              updatedAt: new Date('2026-01-02T03:04:05.000Z'),
              type: 'person',
            },
          ],
        ]) as any,
      );

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect((result as any).people[0]).toEqual(
        expect.objectContaining({
          id: 'person-1',
          spacePersonId: 'space-person-1',
          name: 'Space Person',
          thumbnailPath: '',
          birthDate: '1990-02-03',
          updatedAt: '2026-01-02T03:04:05.000Z',
          type: 'person',
        }),
      );
    });

    it('should map spacePersonId for asset owner in shared space context', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.user1.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.user1.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'space-person-1', isHidden: false }]]),
      );

      const result = await sut.get(authStub.user1, asset.id, 'space-id');

      expect(result).toHaveProperty('people');
      expect((result as any).people.length).toBeGreaterThan(0);
      expect((result as any).people[0].spacePersonId).toBe('space-person-1');
    });

    it('should reject asset owner with explicit spaceId when they are not a member', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.user1.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);

      await expect(sut.get(authStub.user1, asset.id, 'space-id')).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should strip people for asset owner when the asset is not in the specified space', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.user1.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.user1.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set());

      const result = await sut.get(authStub.user1, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    it('should filter hidden space persons for asset owner with explicit spaceId', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.user1.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.user1.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'space-person-1', isHidden: true }]]),
      );

      const result = await sut.get(authStub.user1, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    it('should filter unmapped people for asset owner with explicit spaceId', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.user1.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.user1.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(new Map());

      const result = await sut.get(authStub.user1, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    it('should not expose unassigned faces for space member with spaceId', async () => {
      const asset = AssetFactory.from().exif().face({ id: 'unassigned-face-id' }).build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(new Map());

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect(result).not.toHaveProperty('unassignedFaces');
    });

    // #796 POLICY REVERSAL (was 'should strip people for space member without spaceId'): when no
    // space resolves for the asset, the viewer is treated as a plain reader and sees the people.
    it('should expose people for space member without spaceId', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect((result as AssetResponseDto).people).toEqual([expect.objectContaining({ id: 'person-1' })]);
    });

    it('should reject non-member spaceId', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);

      await expect(sut.get(authStub.admin, asset.id, 'space-id')).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should filter hidden space persons', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'space-person-1', isHidden: true }]]),
      );

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    it('should filter persons without space person mapping', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(new Map());

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    // #796 POLICY REVERSAL: these two previously asserted people were stripped for partner and
    // album access ("should still strip people for ..."). Who is in a photo is now treated as
    // read-only metadata that travels with read access to the asset, so a viewer reaching an asset
    // outside any space sees the people on it. Hidden people are still withheld (below), and the
    // shared-link case below is unchanged — an anonymous link holder still gets nothing.
    it('should expose people for partner access', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect((result as AssetResponseDto).people).toEqual([expect.objectContaining({ id: 'person-1' })]);
    });

    it('should expose people for album access', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect((result as AssetResponseDto).people).toEqual([expect.objectContaining({ id: 'person-1' })]);
    });

    it('should withhold hidden people for album access', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person', isHidden: true }))
        .build();
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect(result).toHaveProperty('people', []);
    });

    it('should still strip people for shared link access', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);

      const result = await sut.get(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink!, showExif: true } },
        asset.id,
      );

      expect(result).toHaveProperty('people', []);
    });

    it('should preserve people for owner access', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.admin.user.id })
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect(result).toHaveProperty('people');
      expect((result as any).people.length).toBeGreaterThan(0);
    });

    it('should overlay identity-resolved birthday for owner viewing their own asset', async () => {
      // A birthday set in a shared space is resolved at read time against the face identity and is
      // never written back to `person.birthDate`. When the owner views their own asset (no space
      // context), the raw person row has a null birthDate, so the detail view shows no age unless
      // the identity-wide resolution is overlaid here (mirroring PersonService.getById).
      const asset = AssetFactory.from({ ownerId: authStub.admin.user.id })
        .exif()
        .face({}, (f) =>
          f.person({ personGroupId: 'person-1', name: 'Raw Name', identityId: 'identity-1', birthDate: null }),
        )
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.faceIdentity.getResolvedPersonByIdentityId.mockResolvedValue({
        id: 'person-1',
        name: 'Resolved Name',
        birthDate: '1990-05-15',
      } as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect(mocks.faceIdentity.getResolvedPersonByIdentityId).toHaveBeenCalledWith(
        authStub.admin.user.id,
        'identity-1',
      );
      expect((result as any).people).toHaveLength(1);
      // Mirrors PersonService.getById: both name and birthday are taken from the identity resolution.
      expect((result as any).people[0].birthDate).toBe('1990-05-15');
      expect((result as any).people[0].name).toBe('Resolved Name');
    });

    it('should not resolve identity metadata for an owner person without an identity', async () => {
      const asset = AssetFactory.from({ ownerId: authStub.admin.user.id })
        .exif()
        .face({}, (f) =>
          f.person({ personGroupId: 'person-1', name: 'Test Person', identityId: null, birthDate: null }),
        )
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect(mocks.faceIdentity.getResolvedPersonByIdentityId).not.toHaveBeenCalled();
      expect((result as any).people[0].birthDate).toBeNull();
    });

    it('should strip people when asset is not in the specified space', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set());

      const result = await sut.get(authStub.admin, asset.id, 'space-id');

      expect(result).toHaveProperty('people', []);
    });

    // The explicit-spaceId branch must report the SAME `resolvedSpaceId` the inferred branch below
    // does. It used to omit it, so a client re-reading an asset WITH the space id got a response
    // whose resolved space had vanished -- and `canEditSpacePeople` falls back to that field when
    // the route carries no space, so the People-row edit controls turned themselves off after a
    // face edit on /photos/:id until the panel was closed and reopened.
    it('should report resolvedSpaceId when the space is given explicitly', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.getMember.mockResolvedValue({ userId: authStub.admin.user.id } as any);
      mocks.access.asset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'sp-1', isHidden: false }]]),
      );

      const result = await sut.get(authStub.admin, asset.id, 'space-1');

      expect((result as any).resolvedSpaceId).toBe('space-1');
    });

    it('should keep people for space member without spaceId (fallback)', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' });
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'sp-1', isHidden: false }]]),
      );

      const result = await sut.get(authStub.admin, asset.id);

      expect(result).toHaveProperty('people');
      expect((result as any).people.length).toBeGreaterThan(0);
      expect((result as any).resolvedSpaceId).toBe('space-1');
    });

    // #796 POLICY REVERSAL (was 'should strip people when fallback finds no space').
    it('should expose people when fallback finds no space', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = await sut.get(authStub.admin, asset.id);

      expect((result as AssetResponseDto).people).toEqual([expect.objectContaining({ id: 'person-1' })]);
      expect(result).not.toHaveProperty('resolvedSpaceId');
    });

    it('should filter hidden persons in fallback path', async () => {
      const asset = AssetFactory.from()
        .exif()
        .face({}, (f) => f.person({ personGroupId: 'person-1', name: 'Test Person' }))
        .build();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' });
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(
        new Map([['person-1', { id: 'sp-1', isHidden: true }]]),
      );

      const result = await sut.get(authStub.admin, asset.id);

      expect(result).toHaveProperty('people', []);
    });

    it('should throw an error for no access', async () => {
      await expect(sut.get(authStub.admin, AssetFactory.create().id)).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.getById).not.toHaveBeenCalled();
    });

    it('should throw an error for an invalid shared link', async () => {
      await expect(sut.get(authStub.adminSharedLink, AssetFactory.create().id)).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.access.asset.checkOwnerAccess).not.toHaveBeenCalled();
      expect(mocks.asset.getById).not.toHaveBeenCalled();
    });

    it('should throw an error if the asset could not be found', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      await expect(sut.get(authStub.admin, asset.id)).rejects.toBeInstanceOf(BadRequestException);
    });
  });

  describe('updateFavorites', () => {
    it('rejects a shared-link session outright — no repository write happens (E6, §5.1)', async () => {
      const auth = AuthFactory.from().sharedLink().build();

      await expect(sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.access.asset.checkOwnerAccess).not.toHaveBeenCalled();
      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
    });

    it('requires read access to every id — denial creates no row', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
    });

    it('calls addAll for the CALLER only when isFavorite is true', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));

      await sut.updateFavorites(auth, { ids: ['asset-1', 'asset-2'], isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1', 'asset-2']);
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
    });

    it('calls removeAll for the CALLER only when isFavorite is false', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: false });

      expect(mocks.assetFavorite.removeAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
    });

    it('favorites an asset the caller only has space-read (not owner/editor) access to (E3)', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
    });

    it('elevated session permission does not change WHO the write is attributed to (E7)', async () => {
      const auth = AuthFactory.from().session({ hasElevatedPermission: true }).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true });

      // Still always the caller — elevated permission only ever widens the caller's OWN read
      // access (e.g. their own Locked assets), never lets them write on someone else's behalf.
      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
    });
  });

  describe('update', () => {
    it('should require asset write access for the id', async () => {
      await expect(
        sut.update(authStub.admin, 'asset-1', { visibility: AssetVisibility.Timeline }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it.each([
      { field: 'description', dto: { description: 'Test description' }, paths: [] },
      { field: 'favorite', dto: { isFavorite: true }, paths: [Resource.assetStatistics(), Resource.mapMarkers()] },
      { field: 'location', dto: { latitude: 10, longitude: 20 }, paths: [Resource.mapMarkers()] },
      {
        field: 'visibility',
        dto: { visibility: AssetVisibility.Archive },
        paths: [Resource.assetStatistics(), ...visibilityPaths],
      },
    ])('should tell the owner about a changed $field', async ({ dto, paths }) => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.from().owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));

      await sut.update(auth, asset.id, dto);

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.asset(asset), ...paths] });
    });

    it('should not tell anyone when nothing changes', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));

      await sut.update(authStub.admin, asset.id, {});

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should update the asset', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));

      await sut.update(authStub.admin, asset.id, { isFavorite: true });

      // #763: isFavorite is stripped from the direct column write and rerouted to the caller's own
      // AssetFavoriteRepository row — the update return path still threads the caller's id to
      // project isFavoriteForUser from the (now up to date) asset_favorite table.
      expect(mocks.asset.update).toHaveBeenCalledWith({ id: asset.id }, authStub.admin.user.id);
      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(authStub.admin.user.id, [asset.id]);
      expect(mocks.websocket.clientSend).toHaveBeenCalledWith(
        'on_asset_update',
        authStub.admin.user.id,
        expect.objectContaining({ id: asset.id }),
      );
    });

    it('should update the exif description', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));

      await sut.update(authStub.admin, asset.id, { description: 'Test description' });

      expect(mocks.asset.upsertExif).toHaveBeenCalledWith(
        expect.objectContaining({
          exif: { assetId: asset.id, description: 'Test description', lockedProperties: ['description'] },
          lockedPropertiesBehavior: 'append',
        }),
      );
    });

    it('should update the exif rating', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(asset));
      mocks.asset.update.mockResolvedValueOnce(getForAsset(asset));

      await sut.update(authStub.admin, asset.id, { rating: 3 });

      expect(mocks.asset.upsertExif).toHaveBeenCalledWith(
        expect.objectContaining({
          exif: {
            assetId: asset.id,
            rating: 3,
            lockedProperties: ['rating'],
          },
          lockedPropertiesBehavior: 'append',
        }),
      );

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SidecarWrite, data: { id: asset.id } });
    });

    it('should fail linking a live video if the motion part could not be found', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      await expect(
        sut.update(auth, asset.id, {
          livePhotoVideoId: 'unknown',
        }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: asset.id,
        livePhotoVideoId: 'unknown',
      });
      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: 'unknown',
        visibility: AssetVisibility.Timeline,
      });
      expect(mocks.event.emit).not.toHaveBeenCalledWith('AssetShow', {
        assetId: 'unknown',
        userId: auth.user.id,
      });
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should fail linking a live video if the motion part is not a video', async () => {
      const auth = AuthFactory.create();
      const motionAsset = AssetFactory.from().owner(auth.user).build();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      await expect(
        sut.update(authStub.admin, asset.id, {
          livePhotoVideoId: motionAsset.id,
        }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: asset.id,
        livePhotoVideoId: motionAsset.id,
      });
      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: motionAsset.id,
        visibility: AssetVisibility.Timeline,
      });
      expect(mocks.event.emit).not.toHaveBeenCalledWith('AssetShow', {
        assetId: motionAsset.id,
        userId: auth.user.id,
      });
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should fail linking a live video if the motion part has a different owner', async () => {
      const auth = AuthFactory.create();
      const motionAsset = AssetFactory.create({ type: AssetType.Video });
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(motionAsset));

      await expect(
        sut.update(auth, asset.id, {
          livePhotoVideoId: motionAsset.id,
        }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: asset.id,
        livePhotoVideoId: motionAsset.id,
      });
      expect(mocks.asset.update).not.toHaveBeenCalledWith({
        id: motionAsset.id,
        visibility: AssetVisibility.Timeline,
      });
      expect(mocks.event.emit).not.toHaveBeenCalledWith('AssetShow', {
        assetId: motionAsset.id,
        userId: auth.user.id,
      });
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should link a live video', async () => {
      const motionAsset = AssetFactory.create({ type: AssetType.Video, visibility: AssetVisibility.Timeline });
      const stillAsset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([stillAsset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(motionAsset));
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(stillAsset));
      mocks.asset.update.mockResolvedValue(getForAsset(stillAsset));
      const auth = AuthFactory.from(motionAsset.owner).build();

      await sut.update(auth, stillAsset.id, { livePhotoVideoId: motionAsset.id });

      expect(mocks.asset.update).toHaveBeenCalledWith({ id: motionAsset.id, visibility: AssetVisibility.Hidden });
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetHide', { assetId: motionAsset.id, userId: auth.user.id });
      // #763: the update return path now threads the caller's id to project isFavoriteForUser.
      expect(mocks.asset.update).toHaveBeenCalledWith(
        { id: stillAsset.id, livePhotoVideoId: motionAsset.id },
        auth.user.id,
      );
    });

    it('should throw an error if asset could not be found after update', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      await expect(sut.update(AuthFactory.create(), 'asset-1', { isFavorite: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should unlink a live video', async () => {
      const auth = AuthFactory.create();
      const motionAsset = AssetFactory.from({ type: AssetType.Video, visibility: AssetVisibility.Hidden })
        .owner(auth.user)
        .build();
      const asset = AssetFactory.create({ livePhotoVideoId: motionAsset.id });
      const unlinkedAsset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(asset));
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(motionAsset));
      mocks.asset.getById.mockResolvedValueOnce(getForAsset(unlinkedAsset));
      mocks.asset.update.mockResolvedValueOnce(getForAsset(unlinkedAsset));

      await sut.update(auth, asset.id, { livePhotoVideoId: null });

      // #763: the update return path now threads the caller's id to project isFavoriteForUser.
      expect(mocks.asset.update).toHaveBeenCalledWith(
        {
          id: asset.id,
          livePhotoVideoId: null,
        },
        auth.user.id,
      );
      expect(mocks.asset.update).toHaveBeenCalledWith({
        id: motionAsset.id,
        visibility: asset.visibility,
      });
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetShow', {
        assetId: motionAsset.id,
        userId: auth.user.id,
      });
    });

    it('should fail unlinking a live video if the asset could not be found', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValueOnce(void 0);

      await expect(sut.update(authStub.admin, asset.id, { livePhotoVideoId: null })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.asset.update).not.toHaveBeenCalled();
      expect(mocks.event.emit).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should not call onBeforeUnlink when unlinking and asset has no livePhotoVideoId', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ livePhotoVideoId: null });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.asset.update.mockResolvedValueOnce(asset as any);

      await sut.update(auth, asset.id, { livePhotoVideoId: null });

      // #763: the update return path now threads the caller's id to project isFavoriteForUser.
      expect(mocks.asset.update).toHaveBeenCalledWith({ id: asset.id, livePhotoVideoId: null }, auth.user.id);
    });

    it('should update latitude and longitude', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(asset as any);
      mocks.map.reverseGeocode.mockResolvedValue({ country: null, state: null, city: null });

      await sut.update(authStub.admin, asset.id, { latitude: 40.7128, longitude: -74.006 });

      expect(mocks.asset.upsertExif).toHaveBeenCalledWith(
        expect.objectContaining({
          exif: expect.objectContaining({
            assetId: asset.id,
            latitude: 40.7128,
            longitude: -74.006,
            lockedProperties: ['latitude', 'longitude'],
          }),
          lockedPropertiesBehavior: 'append',
        }),
      );
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SidecarWrite, data: { id: asset.id } });
    });

    it('should reverse-geocode and persist country/state/city when latitude and longitude are updated', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(asset as any);
      mocks.map.reverseGeocode.mockResolvedValue({ country: 'Germany', state: 'Berlin', city: 'Berlin' });

      await sut.update(authStub.admin, asset.id, { latitude: 52.52, longitude: 13.405 });

      expect(mocks.map.reverseGeocode).toHaveBeenCalledWith({ latitude: 52.52, longitude: 13.405 });
      expect(mocks.asset.upsertExif).toHaveBeenCalledWith(
        expect.objectContaining({
          exif: expect.objectContaining({
            assetId: asset.id,
            latitude: 52.52,
            longitude: 13.405,
            country: 'Germany',
            state: 'Berlin',
            city: 'Berlin',
            lockedProperties: ['latitude', 'longitude'],
          }),
          lockedPropertiesBehavior: 'append',
        }),
      );
    });

    it('should not call reverse geocoding when latitude and longitude are not updated', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(asset as any);

      await sut.update(authStub.admin, asset.id, { description: 'New description' });

      expect(mocks.map.reverseGeocode).not.toHaveBeenCalled();
    });

    it('purges direct/album/library space paths when a single PUT sets visibility Hidden (security-4)', async () => {
      const asset = AssetFactory.create({ visibility: AssetVisibility.Timeline });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Hidden });

      await sut.update(AuthFactory.create({ id: asset.ownerId }), asset.id, { visibility: AssetVisibility.Hidden });

      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).toHaveBeenCalledWith([asset.id]);
      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
    });

    it('removes from all albums AND purges when a single PUT sets visibility Locked (security-4)', async () => {
      const asset = AssetFactory.create({ visibility: AssetVisibility.Timeline });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Locked });

      await sut.update(AuthFactory.create({ id: asset.ownerId }), asset.id, { visibility: AssetVisibility.Locked });

      expect(mocks.album.removeAssetsFromAll).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).not.toHaveBeenCalled(); // Locked → removeAssetsFromAll covers albums
    });

    it('restores direct/album space paths when a single PUT sets visibility Timeline (security-4)', async () => {
      const asset = AssetFactory.create({ visibility: AssetVisibility.Hidden });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Timeline });

      await sut.update(AuthFactory.create({ id: asset.ownerId }), asset.id, { visibility: AssetVisibility.Timeline });

      expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).toHaveBeenCalledWith([asset.id]);
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
    });

    it('does not run any visibility transition when a single PUT omits visibility (security-4)', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), isFavorite: true });

      await sut.update(AuthFactory.create({ id: asset.ownerId }), asset.id, { isFavorite: true });

      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    it('rejects a single-PUT visibility change on a non-owned (space-edit) asset (rbac-3)', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ visibility: AssetVisibility.Timeline });
      // Caller does not own the asset but has space-edit rights → AssetUpdate gate passes.
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Locked });

      await expect(sut.update(auth, asset.id, { visibility: AssetVisibility.Locked })).rejects.toBeInstanceOf(
        ForbiddenException,
      );

      expect(mocks.asset.update).not.toHaveBeenCalled();
      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
    });

    it('rejects setting livePhotoVideoId on a non-owned (space-edit) asset (rbac-3)', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      const motionId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));

      await expect(sut.update(auth, asset.id, { livePhotoVideoId: motionId })).rejects.toBeInstanceOf(
        ForbiddenException,
      );

      // Guard runs before onBeforeLink, so the motion-link side-effects never execute.
      expect(mocks.asset.update).not.toHaveBeenCalled();
    });

    // #763: the alias writes only the caller's own overlay row — never the owner's — so it is not owner-gated,
    // and a favorite-only write is private state, not an edit to attribute in the space feed.
    it('lets a space editor favorite a non-owned asset via the single-PUT alias without logging an edit (#763)', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));

      await sut.update(auth, asset.id, { isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, [asset.id]);
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('allows changing visibility on an asset the caller owns even as a space editor (rbac-3)', async () => {
      const asset = AssetFactory.create({ visibility: AssetVisibility.Timeline });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Archive });

      const auth = AuthFactory.create({ id: asset.ownerId });
      await sut.update(auth, asset.id, { visibility: AssetVisibility.Archive });

      // #763: the update return path now threads the caller's id to project isFavoriteForUser.
      expect(mocks.asset.update).toHaveBeenCalledWith(
        { id: asset.id, visibility: AssetVisibility.Archive },
        auth.user.id,
      );
    });
  });

  describe('onAssetHide / onAssetShow', () => {
    it('purges direct/album/library space paths when a motion asset is hidden (motion bypass)', async () => {
      const assetId = newUuid();
      await sut.onAssetHide({ assetId, userId: newUuid() });
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith([assetId]);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).toHaveBeenCalledWith([assetId]);
      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).toHaveBeenCalledWith([assetId]);
    });

    it('restores direct/album space paths when a motion asset is shown again (motion bypass)', async () => {
      const assetId = newUuid();
      await sut.onAssetShow({ assetId, userId: newUuid() });
      expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).toHaveBeenCalledWith([assetId]);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).toHaveBeenCalledWith([assetId]);
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
    });
  });

  describe('updateAll', () => {
    it('should require asset write access for all ids', async () => {
      const auth = AuthFactory.create();
      await expect(sut.updateAll(auth, { ids: ['asset-1'] })).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it.each([
      { field: 'description', dto: { description: 'Test description' }, paths: [] },
      { field: 'favorite', dto: { isFavorite: true }, paths: [Resource.mapMarkers()] },
      { field: 'duplicate', dto: { duplicateId: null }, paths: [Resource.duplicates()] },
      { field: 'visibility', dto: { visibility: AssetVisibility.Archive }, paths: visibilityPaths },
    ])('should tell the owner about a changed $field', async ({ dto, paths }) => {
      const auth = AuthFactory.create();
      const [asset1, asset2] = [AssetFactory.create(), AssetFactory.create()];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset1.id, asset2.id]));

      await sut.updateAll(auth, { ids: [asset1.id, asset2.id], ...dto });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.assets(), ...paths] });
    });

    it('should not tell anyone when nothing changes', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(AuthFactory.create(), { ids: ['asset-1'] });

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should update all assets', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));

      await sut.updateAll(auth, { ids: ['asset-1', 'asset-2'], visibility: AssetVisibility.Archive });

      expect(mocks.asset.updateAll).toHaveBeenCalledWith(['asset-1', 'asset-2'], {
        visibility: AssetVisibility.Archive,
      });
    });

    it('rejects a bulk visibility change that includes a non-owned (space-edit) asset (rbac-3)', async () => {
      const auth = AuthFactory.create();
      // Editor owns asset-1; has space-edit rights over asset-2 (another member's asset) → AssetUpdate gate passes.
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-2']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
        AssetFactory.create({ id: 'asset-2', visibility: AssetVisibility.Timeline }),
      ]);

      await expect(
        sut.updateAll(auth, { ids: ['asset-1', 'asset-2'], visibility: AssetVisibility.Locked }),
      ).rejects.toBeInstanceOf(ForbiddenException);

      // The destructive cascade must NOT have fired for anyone (guard runs before the write + side-effects).
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).not.toHaveBeenCalled();
    });

    it('allows a space editor to change a metadata field on a non-owned asset (existing policy) (rbac-3)', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-2']));

      await sut.updateAll(auth, { ids: ['asset-2'], rating: 3 });

      // No owner-only field → the owner-split guard never runs → editor keeps their metadata-edit capability.
      expect(mocks.asset.updateAllExif).toHaveBeenCalledWith(['asset-2'], { rating: 3 });
    });

    // duplicateId is the owner's duplicate clean-up — not part of the space-editor grant.
    it('rejects a bulk duplicateId change that includes a non-owned (space-edit) asset (rbac-3)', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-2']));

      await expect(sut.updateAll(auth, { ids: ['asset-1', 'asset-2'], duplicateId: null })).rejects.toBeInstanceOf(
        ForbiddenException,
      );

      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
    });

    // #763: the deprecated isFavorite alias writes only the caller's own overlay row, so a space editor
    // favoriting a member's asset is allowed — and, being private state, it is not logged as an edit.
    it('lets a space editor favorite a non-owned asset via the alias without logging a cross-owner edit (#763)', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(['asset-2']));
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set(['asset-2']));

      await sut.updateAll(auth, { ids: ['asset-2'], isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-2']);
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.findSpaceForAssetAndUser).not.toHaveBeenCalled();
    });

    it('should emit a websocket event if a sidecar write is not necessary', async () => {
      const auth = AuthFactory.create();
      const asset1 = AssetFactory.from().owner(auth.user).build();
      const asset2 = AssetFactory.from().owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset1.id, asset2.id]));
      mocks.asset.getByIds.mockResolvedValue([asset1, asset2]);

      await sut.updateAll(auth, { ids: [asset1.id, asset2.id], visibility: AssetVisibility.Archive });

      expect(mocks.asset.updateAll).toHaveBeenCalledWith([asset1.id, asset2.id], {
        visibility: AssetVisibility.Archive,
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
      expect(mocks.websocket.clientSend).toHaveBeenCalledTimes(2);
    });

    it('should not update Assets table if no relevant fields are provided', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.map.reverseGeocode.mockResolvedValue({ country: null, state: null, city: null });

      await sut.updateAll(auth, {
        ids: ['asset-1'],
        latitude: 0,
        longitude: 0,
        isFavorite: undefined,
        duplicateId: undefined,
        rating: undefined,
      });
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
    });

    it('should update Assets table if visibility field is provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.map.reverseGeocode.mockResolvedValue({ country: null, state: null, city: null });

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        latitude: 0,
        longitude: 0,
        visibility: AssetVisibility.Archive,
        isFavorite: false,
        duplicateId: undefined,
        rating: undefined,
      });
      expect(mocks.asset.updateAll).toHaveBeenCalled();
      expect(mocks.asset.updateAllExif).toHaveBeenCalledWith(['asset-1'], {
        latitude: 0,
        longitude: 0,
        country: null,
        state: null,
        city: null,
      });
      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SidecarWrite, data: { id: 'asset-1' } }]);
    });

    it('should update exif table if latitude field is provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.map.reverseGeocode.mockResolvedValue({ country: null, state: null, city: null });
      const dateTimeOriginal = new Date().toISOString();
      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        latitude: 30,
        longitude: 50,
        dateTimeOriginal,
        duplicateId: undefined,
        rating: undefined,
      });
      // #763: no visibility/duplicateId set → assetDto is empty → assetRepository.updateAll is
      // correctly NOT called (isFavorite no longer keeps it non-empty, see the test above).
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
      expect(mocks.asset.updateAllExif).toHaveBeenCalledWith(['asset-1'], {
        dateTimeOriginal,
        latitude: 30,
        longitude: 50,
        country: null,
        state: null,
        city: null,
      });
      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SidecarWrite, data: { id: 'asset-1' } }]);
    });

    it('should reverse-geocode and persist country/state/city when bulk-updating latitude and longitude', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));
      mocks.map.reverseGeocode.mockResolvedValue({ country: 'France', state: 'Île-de-France', city: 'Paris' });

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1', 'asset-2'],
        latitude: 48.8566,
        longitude: 2.3522,
        isFavorite: undefined,
        duplicateId: undefined,
        rating: undefined,
      });

      expect(mocks.map.reverseGeocode).toHaveBeenCalledTimes(1);
      expect(mocks.map.reverseGeocode).toHaveBeenCalledWith({ latitude: 48.8566, longitude: 2.3522 });
      expect(mocks.asset.updateAllExif).toHaveBeenCalledWith(['asset-1', 'asset-2'], {
        latitude: 48.8566,
        longitude: 2.3522,
        country: 'France',
        state: 'Île-de-France',
        city: 'Paris',
      });
    });

    it('should update Assets table if duplicateId is provided as null', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.map.reverseGeocode.mockResolvedValue({ country: null, state: null, city: null });

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        latitude: 0,
        longitude: 0,
        isFavorite: undefined,
        duplicateId: null,
        rating: undefined,
      });
      expect(mocks.asset.updateAll).toHaveBeenCalled();
    });

    it('should update exif table if dateTimeRelative and timeZone field is provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      const dateTimeRelative = 35;
      const timeZone = 'UTC+2';
      mocks.asset.updateDateTimeOriginal.mockResolvedValue([
        { assetId: 'asset-1', dateTimeOriginal: new Date('2020-02-25T04:41:00'), timeZone },
      ]);
      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        dateTimeRelative,
        timeZone,
      });
      expect(mocks.asset.updateDateTimeOriginal).toHaveBeenCalledWith(['asset-1'], dateTimeRelative, timeZone);
      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SidecarWrite, data: { id: 'asset-1' } }]);
    });

    it('should remove assets from all albums when visibility is Locked', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        visibility: AssetVisibility.Locked,
      });

      expect(mocks.album.removeAssetsFromAll).toHaveBeenCalledWith(['asset-1']);
    });

    it('should not remove assets from albums when visibility is not Locked', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        visibility: AssetVisibility.Archive,
      });

      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
    });

    it.each([[AssetVisibility.Hidden], [AssetVisibility.Locked]])(
      'should purge direct space assets from member devices when visibility is %s',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
        mocks.asset.getByIds.mockResolvedValue([
          AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
        ]);

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
        expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).not.toHaveBeenCalled();
      },
    );

    it.each([[AssetVisibility.Timeline], [AssetVisibility.Archive]])(
      'should re-add direct space assets to member devices when visibility is %s',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
        mocks.asset.getByIds.mockResolvedValue([
          AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Hidden }),
        ]);

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).toHaveBeenCalledWith(['asset-1']);
        expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
      },
    );

    it.each([[AssetVisibility.Timeline], [AssetVisibility.Archive]])(
      'L4: should re-deliver library-asset EXIF to member devices when visibility is %s (restore)',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
        mocks.asset.getByIds.mockResolvedValue([
          AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Hidden }),
        ]);

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        // The asset ROW restore is automatic (asset.updateId bump); EXIF needs its own restore emit
        // because a visibility flip never touches asset_exif.updateId.
        expect(mocks.sharedSpace.emitLibraryAssetVisibilityRestore).toHaveBeenCalledWith(['asset-1']);
      },
    );

    it('should not touch direct space assets when visibility is not provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, { ids: ['asset-1'], isFavorite: true });

      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    // Slice 1: album-path purge/restore dispatch assertions.
    it('should purge album-linked space assets when visibility is Hidden', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
      ]);

      await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility: AssetVisibility.Hidden });

      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    it('should NOT purge album-linked assets when visibility is Locked (removeAssetsFromAll covers it)', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
      ]);

      await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility: AssetVisibility.Locked });

      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    it.each([[AssetVisibility.Timeline], [AssetVisibility.Archive]])(
      'should re-add album-linked space assets to member devices when visibility is %s',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
        mocks.asset.getByIds.mockResolvedValue([
          AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Hidden }),
        ]);

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).toHaveBeenCalledWith(['asset-1']);
        expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).not.toHaveBeenCalled();
      },
    );

    it('should not touch album-linked space assets when visibility is not provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, { ids: ['asset-1'], isFavorite: true });

      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    // Slice 2: library-path purge dispatch assertions.
    it.each([[AssetVisibility.Hidden], [AssetVisibility.Locked]])(
      'should purge library-linked space assets when visibility is %s',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
        mocks.asset.getByIds.mockResolvedValue([
          AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
        ]);

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
      },
    );

    it.each([[AssetVisibility.Timeline], [AssetVisibility.Archive]])(
      'should NOT purge library-linked space assets when visibility is %s',
      async (visibility) => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

        await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility });

        expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).not.toHaveBeenCalled();
      },
    );

    it('should not call emitLibraryAssetVisibilityPurge when visibility is not provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, { ids: ['asset-1'], isFavorite: true });

      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).not.toHaveBeenCalled();
    });

    it('should not call updateAllExif when no exif fields are provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        isFavorite: true,
      });

      expect(mocks.asset.updateAllExif).not.toHaveBeenCalled();
    });

    it('should call updateDateTimeOriginal when dateTimeRelative is non-zero', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        dateTimeRelative: 10,
      });

      expect(mocks.asset.updateDateTimeOriginal).toHaveBeenCalledWith(['asset-1'], 10, undefined);
    });

    it('should call updateDateTimeOriginal when timeZone is provided', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateAll(authStub.admin, {
        ids: ['asset-1'],
        timeZone: 'America/New_York',
      });

      expect(mocks.asset.updateDateTimeOriginal).toHaveBeenCalledWith(['asset-1'], undefined, 'America/New_York');
    });

    it('DOES re-purge an already-Hidden asset so a retry after a failed emit converges (M3)', async () => {
      // Simulates the post-failed-write retry: the first request's UPDATE committed (asset is now
      // Hidden) but the emit never reached the caller (crash/timeout) — a retry re-reads prior=Hidden.
      // Gating purgeIds on "prior was shareable" would silently no-op here and leave the member's
      // device holding stale bytes forever. M3 makes the purge unconditional on a non-shareable next.
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Hidden }),
      ]);
      await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility: AssetVisibility.Hidden });
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
      expect(mocks.sharedSpace.emitLibraryAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
    });

    it('does NOT purge or restore on a Timeline→Archive move (both shareable, correctness-8)', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
      ]);
      await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility: AssetVisibility.Archive });
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.emitDirectAssetVisibilityRestore).not.toHaveBeenCalled();
    });

    it('purges ALL non-shareable-next assets in a mixed bulk flip, including one already Hidden (M3 retry-convergence)', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));
      // asset-1 crosses Timeline→Hidden; asset-2 was already Hidden (simulates a retry after a failed
      // emit on a prior request that committed the write but never delivered the purge).
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Timeline }),
        AssetFactory.create({ id: 'asset-2', visibility: AssetVisibility.Hidden }),
      ]);
      await sut.updateAll(authStub.admin, {
        ids: ['asset-1', 'asset-2'],
        isFavorite: true,
        visibility: AssetVisibility.Hidden,
      });
      // M3: purge is unconditional on a non-shareable next — both ids are re-affirmed, not just the crosser.
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1', 'asset-2']);
      expect(mocks.sharedSpace.emitAlbumAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1', 'asset-2']);
    });

    it('re-locking an already-Locked asset still strips it from albums (M-1 retry-convergence)', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.asset.getByIds.mockResolvedValue([
        AssetFactory.create({ id: 'asset-1', visibility: AssetVisibility.Locked }),
      ]);
      await sut.updateAll(authStub.admin, { ids: ['asset-1'], visibility: AssetVisibility.Locked });
      // M-1: the album strip is now UNCONDITIONAL on Locked (no prior!==Locked "lock-once" gate). A crash
      // between the visibility UPDATE and the strip left the album_asset rows with no tombstone, and the old
      // gate then read prior=Locked on retry and skipped the strip forever (durable on-device leak + silent
      // re-share on unlock). Re-running is idempotent (already-stripped → zero rows) and recovers a crashed
      // first attempt (deletes surviving rows → the delete-audit trigger fires the tombstone).
      expect(mocks.album.removeAssetsFromAll).toHaveBeenCalledWith(['asset-1']);
      // The direct purge stays unconditional/idempotent on a non-shareable next (M3).
      expect(mocks.sharedSpace.emitDirectAssetVisibilityPurge).toHaveBeenCalledWith(['asset-1']);
    });

    it('does not strip albums on a Locked transition with an empty id list (M-1 empty-batch guard)', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.asset.getByIds.mockResolvedValue([]);
      // An empty ids array is API-reachable (PUT /assets {ids:[], visibility:locked}). removeAssetsFromAll
      // has no empty guard and an empty `IN ()` is invalid SQL, so the strip must be length-gated.
      await sut.updateAll(authStub.admin, { ids: [], visibility: AssetVisibility.Locked });
      expect(mocks.album.removeAssetsFromAll).not.toHaveBeenCalled();
    });
  });

  describe('deleteAll', () => {
    it('should require asset delete access for all ids', async () => {
      await expect(
        sut.deleteAll(authStub.user1, {
          ids: ['asset-1'],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should tell the owner about the trashed assets', async () => {
      const auth = AuthFactory.create();
      const [asset1, asset2] = [AssetFactory.create(), AssetFactory.create()];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset1.id, asset2.id]));

      await sut.deleteAll(auth, { ids: [asset1.id, asset2.id] });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.assets(), ...visibilityPaths] });
    });

    it('should force delete a batch of assets', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset1', 'asset2']));

      await sut.deleteAll(authStub.user1, { ids: ['asset1', 'asset2'], force: true });

      expect(mocks.event.emit).toHaveBeenCalledWith('AssetDeleteAll', {
        assetIds: ['asset1', 'asset2'],
        userId: 'user-id',
      });
    });

    it('should soft delete a batch of assets', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset1', 'asset2']));

      await sut.deleteAll(authStub.user1, { ids: ['asset1', 'asset2'], force: false });

      expect(mocks.asset.updateAll).toHaveBeenCalledWith(['asset1', 'asset2'], {
        deletedAt: expect.any(Date),
        status: AssetStatus.Trashed,
      });
      expect(mocks.job.queue.mock.calls).toEqual([]);
    });

    it('should set status to Deleted for force delete', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset1']));

      await sut.deleteAll(authStub.user1, { ids: ['asset1'], force: true });

      expect(mocks.asset.updateAll).toHaveBeenCalledWith(['asset1'], {
        deletedAt: expect.any(Date),
        status: AssetStatus.Deleted,
      });
    });

    it('should emit AssetTrashAll for soft delete', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset1']));

      await sut.deleteAll(authStub.user1, { ids: ['asset1'], force: false });

      expect(mocks.event.emit).toHaveBeenCalledWith('AssetTrashAll', {
        assetIds: ['asset1'],
        userId: authStub.user1.user.id,
      });
    });
  });

  describe('copy', () => {
    it('should require asset copy access', async () => {
      await expect(sut.copy(AuthFactory.create(), { sourceId: newUuid(), targetId: newUuid() })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should tell the owner about the copied albums, shared links, stack and favorite', async () => {
      const auth = AuthFactory.create();
      const source = AssetFactory.from({ isFavorite: true }).owner(auth.user).stack().build();
      const target = AssetFactory.from().owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([source.id, target.id]));
      mocks.asset.getForCopy
        .mockResolvedValueOnce({ ...source, files: [] })
        .mockResolvedValueOnce({ ...target, files: [] });
      mocks.sharedLinkAsset.copySharedLinks.mockResolvedValue([]);

      await sut.copy(auth, { sourceId: source.id, targetId: target.id });

      expectResourceEvents(mocks, {
        userIds: [auth.user.id],
        changed: [
          Resource.asset(target),
          Resource.albums(),
          Resource.sharedLinks(),
          Resource.stacks(),
          Resource.assetStatistics(),
        ],
      });
    });
  });

  describe('handleAssetDeletionCheck', () => {
    beforeAll(() => {
      vi.useFakeTimers();
    });

    afterAll(() => {
      vi.useRealTimers();
    });

    it('should immediately queue assets for deletion if trash is disabled', async () => {
      const asset = AssetFactory.create();

      mocks.assetJob.streamForDeletedJob.mockReturnValue(makeStream([asset]));
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: false } });

      await expect(sut.handleAssetDeletionCheck()).resolves.toBe(JobStatus.Success);

      expect(mocks.assetJob.streamForDeletedJob).toHaveBeenCalledWith(new Date());
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetDelete, data: { id: asset.id, deleteOnDisk: true } },
      ]);
    });

    it('should queue assets for deletion after trash duration', async () => {
      const asset = AssetFactory.create();

      mocks.assetJob.streamForDeletedJob.mockReturnValue(makeStream([asset]));
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: true, days: 7 } });

      await expect(sut.handleAssetDeletionCheck()).resolves.toBe(JobStatus.Success);

      expect(mocks.assetJob.streamForDeletedJob).toHaveBeenCalledWith(DateTime.now().minus({ days: 7 }).toJSDate());
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetDelete, data: { id: asset.id, deleteOnDisk: true } },
      ]);
    });

    it('should set deleteOnDisk to false for offline assets', async () => {
      const asset = AssetFactory.create({ isOffline: true });

      mocks.assetJob.streamForDeletedJob.mockReturnValue(makeStream([asset]));
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: false } });

      await expect(sut.handleAssetDeletionCheck()).resolves.toBe(JobStatus.Success);

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetDelete, data: { id: asset.id, deleteOnDisk: false } },
      ]);
    });

    it('should handle empty stream', async () => {
      mocks.assetJob.streamForDeletedJob.mockReturnValue(makeStream([]));
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: false } });

      await expect(sut.handleAssetDeletionCheck()).resolves.toBe(JobStatus.Success);

      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });
  });

  describe('handleAssetDeletion', () => {
    // Deleting an asset makes Postgres lock shared_space_person itself to satisfy the
    // representativeFaceId ON DELETE SET NULL foreign key, in face-deletion order. That cycles
    // against concurrent space-people recounts and no application-level ordering can prevent it,
    // so a deadlock victim must be re-driven or the asset silently survives the delete (#864).
    it('retries the delete when postgres picks it as a deadlock victim', async () => {
      const asset = AssetFactory.from().build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      mocks.asset.remove
        .mockRejectedValueOnce(Object.assign(new Error('deadlock detected'), { code: '40P01' }))
        .mockResolvedValue(void 0);

      await expect(sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true })).resolves.toBe(JobStatus.Success);

      expect(mocks.asset.remove).toHaveBeenCalledTimes(2);
    });

    // A retry must re-drive only the delete. If it re-ran the surrounding work the asset would be
    // announced as deleted twice and its files queued for deletion twice.
    it('does not repeat the surrounding work when the delete is retried', async () => {
      const asset = AssetFactory.from().build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      mocks.asset.remove
        .mockRejectedValueOnce(Object.assign(new Error('deadlock detected'), { code: '40P01' }))
        .mockResolvedValue(void 0);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.asset.remove).toHaveBeenCalledTimes(2);
      expect(mocks.sharedSpace.getSpacePersonsForAsset).toHaveBeenCalledTimes(1);
      expect(mocks.event.emit).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
    });

    // Losing a deletion is the one genuinely harmful outcome here: the asset is already
    // soft-deleted, so without a re-queue it lingers until the trash sweep runs, days later.
    // Measured on the unmap repro — even a 5-attempt budget was exhausted once under load.
    it('re-queues the deletion instead of losing it when every retry deadlocks', async () => {
      const asset = AssetFactory.from().build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      mocks.asset.remove.mockRejectedValue(Object.assign(new Error('deadlock detected'), { code: '40P01' }));

      await expect(sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true })).resolves.toBe(JobStatus.Skipped);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetDelete,
        data: { id: asset.id, deleteOnDisk: true },
      });
      // the deletion is never reported as done
      expect(mocks.event.emit).not.toHaveBeenCalled();
    });

    it('does not retry a delete that failed for a non-deadlock reason', async () => {
      const asset = AssetFactory.from().build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      mocks.asset.remove.mockRejectedValue(Object.assign(new Error('nope'), { code: '23503' }));

      await expect(sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true })).rejects.toMatchObject({
        code: '23503',
      });

      expect(mocks.asset.remove).toHaveBeenCalledTimes(1);
    });

    it('should clean up files', async () => {
      const asset = AssetFactory.from()
        .file({ type: AssetFileType.Thumbnail })
        .file({ type: AssetFileType.Preview })
        .file({ type: AssetFileType.FullSize })
        .file({ type: AssetFileType.Preview, isEdited: true })
        .file({ type: AssetFileType.Thumbnail, isEdited: true })
        .build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.job.queue.mock.calls).toEqual([
        [
          {
            name: JobName.FileDelete,
            data: {
              files: [...asset.files.map(({ path }) => path), asset.originalPath],
            },
          },
        ],
      ]);
      expect(mocks.asset.remove).toHaveBeenCalledWith(getForAssetDeletion(asset));
    });

    it('should delete the entire stack if deleted asset was the primary asset and the stack would only contain one asset afterwards', async () => {
      const asset = AssetFactory.from()
        .stack({}, (builder) => builder.asset())
        .build();
      mocks.stack.delete.mockResolvedValue();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.stack.delete).toHaveBeenCalledWith(asset.stackId);
    });

    it('should delete the stack when a non-primary asset is deleted and only the primary would remain', async () => {
      const asset = AssetFactory.from().build();
      const deletionAsset = {
        ...getForAssetDeletion(asset),
        stack: { id: newUuid(), primaryAssetId: newUuid(), assets: [{ id: asset.id }] },
      };
      mocks.stack.delete.mockResolvedValue();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(deletionAsset);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.stack.delete).toHaveBeenCalledWith(deletionAsset.stack.id);
    });

    it('should keep the stack when a non-primary asset is deleted and the primary plus another asset remain', async () => {
      const asset = AssetFactory.from().build();
      const deletionAsset = {
        ...getForAssetDeletion(asset),
        stack: { id: newUuid(), primaryAssetId: newUuid(), assets: [{ id: asset.id }, { id: newUuid() }] },
      };
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(deletionAsset);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.stack.delete).not.toHaveBeenCalled();
      expect(mocks.stack.update).not.toHaveBeenCalled();
    });

    it.each([
      { isOffline: false, deleteOnDisk: true },
      { isOffline: true, deleteOnDisk: false },
    ])('should delete a live photo (isOffline: $isOffline)', async ({ isOffline, deleteOnDisk }) => {
      const motionAsset = AssetFactory.from({ type: AssetType.Video, visibility: AssetVisibility.Hidden }).build();
      const asset = AssetFactory.from({ livePhotoVideoId: motionAsset.id, isOffline })
        .file({ type: AssetFileType.Sidecar })
        .build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      mocks.asset.getLivePhotoCount.mockResolvedValue(0);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.job.queue.mock.calls).toEqual([
        [{ name: JobName.AssetDelete, data: { id: motionAsset.id, deleteOnDisk } }],
        [{ name: JobName.FileDelete, data: { files: deleteOnDisk ? [asset.files[0].path, asset.originalPath] : [] } }],
      ]);
    });

    it('should not delete a live motion part if it is being used by another asset', async () => {
      const asset = AssetFactory.create({ livePhotoVideoId: newUuid() });
      mocks.asset.getLivePhotoCount.mockResolvedValue(2);
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.job.queue.mock.calls).toEqual([
        [{ name: JobName.FileDelete, data: { files: [`/data/library/IMG_${asset.id}.jpg`] } }],
      ]);
    });

    it('should update usage', async () => {
      const asset = AssetFactory.from().exif({ fileSizeInByte: 5000 }).build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(getForAssetDeletion(asset));
      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });
      expect(mocks.user.updateUsage).toHaveBeenCalledWith(asset.ownerId, -5000);
    });

    it('should fail if asset could not be found', async () => {
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(void 0);
      await expect(sut.handleAssetDeletion({ id: AssetFactory.create().id, deleteOnDisk: true })).resolves.toBe(
        JobStatus.Failed,
      );
    });

    it('should not update usage for library assets', async () => {
      const asset = AssetFactory.from({ libraryId: newUuid() }).exif({ fileSizeInByte: 5000 }).build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(asset as any);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.user.updateUsage).not.toHaveBeenCalled();
    });

    it('should not include sidecar and original in file delete when deleteOnDisk is false', async () => {
      const asset = AssetFactory.from()
        .file({ type: AssetFileType.Thumbnail })
        .file({ type: AssetFileType.Sidecar })
        .build();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(asset as any);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: false });

      // Only the thumbnail file should be included, not the sidecar or original
      const fileDeleteCall = mocks.job.queue.mock.calls.find(([call]) => call.name === JobName.FileDelete);
      expect(fileDeleteCall).toBeDefined();
      const files = (fileDeleteCall![0].data as any).files;
      expect(files).not.toContain(asset.originalPath);
    });

    it('should emit AssetDelete event', async () => {
      const asset = AssetFactory.create();
      mocks.assetJob.getForAssetDeletion.mockResolvedValue(asset as any);

      await sut.handleAssetDeletion({ id: asset.id, deleteOnDisk: true });

      expect(mocks.event.emit).toHaveBeenCalledWith('AssetDelete', {
        assetId: asset.id,
        userId: asset.ownerId,
        affectedSpacePersons: [],
      });
    });
  });

  describe('getMetadata', () => {
    it('should require asset read access', async () => {
      await expect(sut.getMetadata(authStub.admin, 'asset-1')).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.asset.getMetadata).not.toHaveBeenCalled();
    });

    it('should return metadata for an asset', async () => {
      const assetId = newUuid();
      const metadata = [{ key: 'test-key', value: { some: 'data' } }];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getMetadata.mockResolvedValue(metadata as any);

      await expect(sut.getMetadata(authStub.admin, assetId)).resolves.toEqual(metadata);
      expect(mocks.asset.getMetadata).toHaveBeenCalledWith(assetId);
    });
  });

  describe('getMetadataByKey', () => {
    it('should require asset read access', async () => {
      await expect(sut.getMetadataByKey(authStub.admin, 'asset-1', 'some-key')).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should throw if metadata key is not found', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getMetadataByKey.mockResolvedValue(void 0);

      await expect(sut.getMetadataByKey(authStub.admin, assetId, 'missing-key')).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should return metadata for a given key', async () => {
      const assetId = newUuid();
      const metadata = { key: 'test-key', value: { some: 'data' } };
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getMetadataByKey.mockResolvedValue(metadata as any);

      await expect(sut.getMetadataByKey(authStub.admin, assetId, 'test-key')).resolves.toEqual(metadata);
      expect(mocks.asset.getMetadataByKey).toHaveBeenCalledWith(assetId, 'test-key');
    });
  });

  describe('deleteMetadataByKey', () => {
    it('should require asset update access', async () => {
      await expect(sut.deleteMetadataByKey(authStub.admin, 'asset-1', 'some-key')).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should delete metadata by key', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));

      await sut.deleteMetadataByKey(authStub.admin, assetId, 'test-key');

      expect(mocks.asset.deleteMetadataByKey).toHaveBeenCalledWith(assetId, 'test-key');
    });
  });

  describe('deleteBulkMetadata', () => {
    it('should require asset update access', async () => {
      await expect(
        sut.deleteBulkMetadata(authStub.admin, { items: [{ assetId: 'asset-1', key: 'some-key' }] }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should delete bulk metadata', async () => {
      const assetId = newUuid();
      const items = [{ assetId, key: 'test-key' }];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));

      await sut.deleteBulkMetadata(authStub.admin, { items } as any);

      expect(mocks.asset.deleteBulkMetadata).toHaveBeenCalledWith(items);
    });
  });

  describe('getOcr', () => {
    it('should require asset read permission', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.getOcr(authStub.admin, 'asset-1')).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.ocr.getByAssetId).not.toHaveBeenCalled();
    });

    it('should return OCR data for an asset', async () => {
      const ocr1 = factory.assetOcr({ text: 'Hello World' });
      const ocr2 = factory.assetOcr({ text: 'Test Image' });
      const asset = AssetFactory.from().exif().build();

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.ocr.getByAssetId.mockResolvedValue([ocr1, ocr2]);
      mocks.asset.getForOcr.mockResolvedValue({ edits: [], ...asset.exifInfo });

      await expect(sut.getOcr(authStub.admin, asset.id)).resolves.toEqual([ocr1, ocr2]);

      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith(
        authStub.admin.user.id,
        new Set([asset.id]),
        undefined,
      );
      expect(mocks.ocr.getByAssetId).toHaveBeenCalledWith(asset.id);
    });

    it('should return empty array when no OCR data exists', async () => {
      const asset = AssetFactory.from().exif().build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.ocr.getByAssetId.mockResolvedValue([]);
      mocks.asset.getForOcr.mockResolvedValue({ edits: [], ...asset.exifInfo });
      await expect(sut.getOcr(authStub.admin, asset.id)).resolves.toEqual([]);

      expect(mocks.ocr.getByAssetId).toHaveBeenCalledWith(asset.id);
    });

    it('should throw if asset is not found for OCR', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.ocr.getByAssetId.mockResolvedValue([]);
      mocks.asset.getForOcr.mockResolvedValue(void 0);

      await expect(sut.getOcr(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
    });
  });

  describe('run', () => {
    it('should run the refresh faces job', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.run(authStub.admin, { assetIds: ['asset-1'], name: AssetJobName.REFRESH_FACES });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.AssetDetectFaces, data: { id: 'asset-1' } }]);
    });

    it('should run the refresh metadata job', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.run(authStub.admin, { assetIds: ['asset-1'], name: AssetJobName.REFRESH_METADATA });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetExtractMetadata, data: { id: 'asset-1' } },
      ]);
    });

    it('should run the refresh thumbnails job', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.run(authStub.admin, { assetIds: ['asset-1'], name: AssetJobName.REGENERATE_THUMBNAIL });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetGenerateThumbnails, data: { id: 'asset-1' } },
      ]);
    });

    it('should run the transcode video', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.run(authStub.admin, { assetIds: ['asset-1'], name: AssetJobName.TRANSCODE_VIDEO });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.AssetEncodeVideo, data: { id: 'asset-1' } }]);
    });

    it('should require asset update access', async () => {
      await expect(
        sut.run(authStub.admin, { assetIds: ['asset-1'], name: AssetJobName.REFRESH_FACES }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should queue jobs for multiple assets', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));

      await sut.run(authStub.admin, { assetIds: ['asset-1', 'asset-2'], name: AssetJobName.REFRESH_FACES });

      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      expect(mocks.job.queueAll.mock.calls[0][0]).toEqual([
        { name: JobName.AssetDetectFaces, data: { id: 'asset-1' } },
        { name: JobName.AssetDetectFaces, data: { id: 'asset-2' } },
      ]);
      const queuedJobNames = mocks.job.queueAll.mock.calls.flatMap(([jobs]) => jobs.map((job) => job.name));
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(queuedJobNames).not.toContain(JobName.AssetDetectFacesQueueAll);
      expect(queuedJobNames).not.toContain(JobName.FacialRecognitionQueueAll);
      expect(queuedJobNames).not.toContain(JobName.FaceIdentityBackfill);
      expect(queuedJobNames).not.toContain(JobName.PersonCleanup);
      expect(mocks.person.deleteFaces).not.toHaveBeenCalled();
      expect(mocks.person.delete).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteAllPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteAllPersons).not.toHaveBeenCalled();
    });

    it('should only enqueue the requested asset face detection job for manual face refresh', async () => {
      const assetId = 'asset-1';
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));

      await sut.run(authStub.admin, { assetIds: [assetId], name: AssetJobName.REFRESH_FACES });

      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      expect(mocks.job.queueAll.mock.calls[0][0]).toEqual([{ name: JobName.AssetDetectFaces, data: { id: assetId } }]);
      const queuedJobNames = mocks.job.queueAll.mock.calls.flatMap(([jobs]) => jobs.map((job) => job.name));
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(queuedJobNames).not.toContain(JobName.AssetDetectFacesQueueAll);
      expect(queuedJobNames).not.toContain(JobName.FacialRecognitionQueueAll);
      expect(queuedJobNames).not.toContain(JobName.FaceIdentityBackfill);
      expect(mocks.person.deleteFaces).not.toHaveBeenCalled();
      expect(mocks.person.delete).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteAllPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteAllPersons).not.toHaveBeenCalled();
    });
  });

  describe('upsertMetadata', () => {
    it('should throw a bad request exception if duplicate keys are sent', async () => {
      const asset = AssetFactory.create();
      const items = [
        { key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } },
        { key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } },
      ];

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      await expect(sut.upsertMetadata(authStub.admin, asset.id, { items })).rejects.toThrow(
        'Duplicate items are not allowed:',
      );

      expect(mocks.asset.upsertBulkMetadata).not.toHaveBeenCalled();
    });

    it('should upsert metadata with unique keys', async () => {
      const asset = AssetFactory.create();
      const items = [{ key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } }];

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.upsertMetadata.mockResolvedValue(items as any);

      await expect(sut.upsertMetadata(authStub.admin, asset.id, { items })).resolves.toEqual(items);

      expect(mocks.asset.upsertMetadata).toHaveBeenCalledWith(asset.id, items);
    });
  });

  describe('upsertBulkMetadata', () => {
    it('should throw a bad request exception if duplicate keys are sent', async () => {
      const asset = AssetFactory.create();
      const items = [
        { assetId: asset.id, key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } },
        { assetId: asset.id, key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } },
      ];

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      await expect(sut.upsertBulkMetadata(authStub.admin, { items })).rejects.toThrow(
        'Duplicate items are not allowed:',
      );

      expect(mocks.asset.upsertBulkMetadata).not.toHaveBeenCalled();
    });

    it('should upsert bulk metadata with unique keys', async () => {
      const asset1 = AssetFactory.create();
      const asset2 = AssetFactory.create();
      const items = [
        { assetId: asset1.id, key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id1' } },
        { assetId: asset2.id, key: AssetMetadataKey.MobileApp, value: { iCloudId: 'id2' } },
      ];

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset1.id, asset2.id]));
      mocks.asset.upsertBulkMetadata.mockResolvedValue(items as any);

      await expect(sut.upsertBulkMetadata(authStub.admin, { items })).resolves.toEqual(items);

      expect(mocks.asset.upsertBulkMetadata).toHaveBeenCalledWith(items);
    });
  });

  describe('copy', () => {
    it('should require asset copy access for both source and target', async () => {
      await expect(sut.copy(authStub.admin, { sourceId: 'source-1', targetId: 'target-1' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should throw if either asset does not exist', async () => {
      const sourceId = newUuid();
      const targetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(void 0);
      mocks.asset.getForCopy.mockResolvedValueOnce({
        id: targetId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/target.jpg',
      });

      await expect(sut.copy(authStub.admin, { sourceId, targetId })).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if source and target are the same', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      const assetData = { id: assetId, stackId: null, isFavorite: false, files: [], originalPath: '/data/img.jpg' };
      mocks.asset.getForCopy.mockResolvedValueOnce(assetData);
      mocks.asset.getForCopy.mockResolvedValueOnce(assetData);

      await expect(sut.copy(authStub.admin, { sourceId: assetId, targetId: assetId })).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should copy albums, shared links, favorite, and queue sidecar jobs', async () => {
      const sourceId = newUuid();
      const targetId = newUuid();
      const sourceAsset = {
        id: sourceId,
        stackId: null,
        isFavorite: true,
        files: [],
        originalPath: '/data/source.jpg',
      };
      const targetAsset = {
        id: targetId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/target.jpg',
      };

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(sourceAsset);
      mocks.asset.getForCopy.mockResolvedValueOnce(targetAsset);
      mocks.sharedLinkAsset.copySharedLinks.mockResolvedValue(void 0 as any);

      await sut.copy(authStub.admin, { sourceId, targetId });

      expect(mocks.album.copyAlbums).toHaveBeenCalledWith({ sourceAssetId: sourceId, targetAssetId: targetId });
      expect(mocks.sharedLinkAsset.copySharedLinks).toHaveBeenCalledWith({
        sourceAssetId: sourceId,
        targetAssetId: targetId,
      });
      // #763 (E20): getForCopy's isFavorite is the ACTING user's own overlay row (see
      // asset.repository.ts), so the copy writes only auth.user.id's row for the target.
      expect(mocks.asset.getForCopy).toHaveBeenCalledWith(sourceId, authStub.admin.user.id);
      expect(mocks.asset.getForCopy).toHaveBeenCalledWith(targetId, authStub.admin.user.id);
      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(authStub.admin.user.id, [targetId]);
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
      expect(mocks.asset.update).not.toHaveBeenCalled();
    });

    it('should clear the target favorite when the acting user did not favorite the source', async () => {
      // #763 (E20): favorite:true (the default) still means "copy the status", including a
      // false status — mirrors the old column-overwrite semantics, just scoped to the actor.
      const sourceId = newUuid();
      const targetId = newUuid();
      const sourceAsset = {
        id: sourceId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/source.jpg',
      };
      const targetAsset = {
        id: targetId,
        stackId: null,
        isFavorite: true,
        files: [],
        originalPath: '/data/target.jpg',
      };

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(sourceAsset);
      mocks.asset.getForCopy.mockResolvedValueOnce(targetAsset);
      mocks.sharedLinkAsset.copySharedLinks.mockResolvedValue(void 0 as any);

      await sut.copy(authStub.admin, { sourceId, targetId });

      expect(mocks.assetFavorite.removeAll).toHaveBeenCalledWith(authStub.admin.user.id, [targetId]);
      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
    });

    it('should skip albums copy when albums flag is false', async () => {
      const sourceId = newUuid();
      const targetId = newUuid();
      const sourceAsset = {
        id: sourceId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/source.jpg',
      };
      const targetAsset = {
        id: targetId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/target.jpg',
      };

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(sourceAsset);
      mocks.asset.getForCopy.mockResolvedValueOnce(targetAsset);
      mocks.sharedLinkAsset.copySharedLinks.mockResolvedValue(void 0 as any);

      await sut.copy(authStub.admin, { sourceId, targetId, albums: false });

      expect(mocks.album.copyAlbums).not.toHaveBeenCalled();
    });

    it('should skip shared links copy when sharedLinks flag is false', async () => {
      const sourceId = newUuid();
      const targetId = newUuid();
      const sourceAsset = {
        id: sourceId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/source.jpg',
      };
      const targetAsset = {
        id: targetId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/target.jpg',
      };

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(sourceAsset);
      mocks.asset.getForCopy.mockResolvedValueOnce(targetAsset);

      await sut.copy(authStub.admin, { sourceId, targetId, sharedLinks: false });

      expect(mocks.sharedLinkAsset.copySharedLinks).not.toHaveBeenCalled();
    });

    it('should skip favorite copy when favorite flag is false', async () => {
      const sourceId = newUuid();
      const targetId = newUuid();
      const sourceAsset = {
        id: sourceId,
        stackId: null,
        isFavorite: true,
        files: [],
        originalPath: '/data/source.jpg',
      };
      const targetAsset = {
        id: targetId,
        stackId: null,
        isFavorite: false,
        files: [],
        originalPath: '/data/target.jpg',
      };

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([sourceId, targetId]));
      mocks.asset.getForCopy.mockResolvedValueOnce(sourceAsset);
      mocks.asset.getForCopy.mockResolvedValueOnce(targetAsset);
      mocks.sharedLinkAsset.copySharedLinks.mockResolvedValue(void 0 as any);

      await sut.copy(authStub.admin, { sourceId, targetId, favorite: false });

      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
    });
  });

  describe('copySidecar', () => {
    const diskSource = { path: '/usr/src/app/upload/user/src.jpg.xmp', type: AssetFileType.Sidecar, isEdited: false };
    const s3Source = { path: 'upload/user/src.jpg.xmp', type: AssetFileType.Sidecar, isEdited: false };
    const diskTargetAsset = { id: 'target-id', originalPath: '/usr/src/app/upload/user/dst.jpg', files: [] };
    const s3TargetAsset = { id: 'target-id', originalPath: 'upload/user/dst.jpg', files: [] };
    let cleanupSpy: ReturnType<typeof vi.fn>;

    beforeEach(() => {
      cleanupSpy = vi.fn().mockResolvedValue(void 0);
      vi.spyOn(sut as any, 'ensureLocalFile').mockImplementation(((p: string) =>
        Promise.resolve({
          localPath: p.startsWith('/') ? p : `/tmp/dl-${path.basename(p)}`,
          cleanup: p.startsWith('/') ? async () => {} : cleanupSpy,
        })) as any);
      mocks.storage.createPlainReadStream.mockReturnValue(Readable.from(['<xml/>']));
    });

    it('disk → disk: copies via storageRepository.copyFile (regression guard)', async () => {
      await (sut as any).copySidecar({ sourceAsset: { files: [diskSource] }, targetAsset: diskTargetAsset });
      expect(mocks.storage.copyFile).toHaveBeenCalledWith(diskSource.path, `${diskTargetAsset.originalPath}.xmp`);
    });

    it('disk → S3: uploads via backend.put', async () => {
      const backendPut = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      await (sut as any).copySidecar({ sourceAsset: { files: [diskSource] }, targetAsset: s3TargetAsset });

      expect(backendPut).toHaveBeenCalledWith(`${s3TargetAsset.originalPath}.xmp`, expect.anything(), {
        contentType: 'application/xml',
      });
    });

    it('S3 → disk: downloads source then copies to disk', async () => {
      await (sut as any).copySidecar({ sourceAsset: { files: [s3Source] }, targetAsset: diskTargetAsset });
      expect(mocks.storage.copyFile).toHaveBeenCalledWith(
        `/tmp/dl-${path.basename(s3Source.path)}`,
        `${diskTargetAsset.originalPath}.xmp`,
      );
      expect(cleanupSpy).toHaveBeenCalledOnce();
    });

    it('S3 → S3: downloads source then uploads to target', async () => {
      const backendPut = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      await (sut as any).copySidecar({ sourceAsset: { files: [s3Source] }, targetAsset: s3TargetAsset });

      expect(backendPut).toHaveBeenCalledOnce();
      expect(cleanupSpy).toHaveBeenCalledOnce();
    });

    it('overwrites an existing target sidecar without an unlink, with source content reaching the put', async () => {
      // Headline behavioral change: no more pre-copy unlink, and the stream handed to backend.put must
      // come from localPath. Mock createPlainReadStream and assert it was called with the source's
      // localPath — proves the stream argument originated from the source, not /dev/null or the target.
      const existingTarget = { ...s3Source, path: `${s3TargetAsset.originalPath}.xmp` };
      const target = { ...s3TargetAsset, files: [existingTarget] };
      const backendPut = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      const sourceStream = Readable.from(['<xml/>']);
      mocks.storage.createPlainReadStream.mockReturnValue(sourceStream);

      await (sut as any).copySidecar({ sourceAsset: { files: [s3Source] }, targetAsset: target });

      expect(mocks.storage.unlink).not.toHaveBeenCalled();
      // createPlainReadStream must be called with the SOURCE's localPath — not the target's path.
      expect(mocks.storage.createPlainReadStream).toHaveBeenCalledWith(`/tmp/dl-${path.basename(s3Source.path)}`);
      expect(backendPut).toHaveBeenCalledOnce();
      // And the stream handed to backend.put must be exactly that stream — guards against an
      // accidental empty buffer or wrong stream reaching the S3 put.
      const [, streamArg] = backendPut.mock.calls[0];
      expect(streamArg).toBe(sourceStream);
    });

    it('succeeds when target has no existing sidecar (files: []) — disk→S3 variant', async () => {
      const backendPut = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      await (sut as any).copySidecar({
        sourceAsset: { files: [diskSource] },
        targetAsset: { ...s3TargetAsset, files: [] },
      });

      expect(backendPut).toHaveBeenCalledOnce();
    });

    it('succeeds when targetAsset.files is undefined (not just empty)', async () => {
      const backendPut = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      await (sut as any).copySidecar({
        sourceAsset: { files: [s3Source] },
        targetAsset: { id: 'target-id', originalPath: s3TargetAsset.originalPath, files: undefined as any },
      });

      expect(backendPut).toHaveBeenCalledOnce();
    });

    it('returns early when source has no sidecar', async () => {
      await (sut as any).copySidecar({ sourceAsset: { files: [] }, targetAsset: s3TargetAsset });
      expect(mocks.storage.copyFile).not.toHaveBeenCalled();
      expect(cleanupSpy).not.toHaveBeenCalled();
    });

    // Source-vs-target-distinct-paths invariant is documented as a code comment in
    // asset.service.ts copySidecar, not as a test — it's a static fact about
    // AssetService.copy rejecting sourceId === targetId, not behavior that
    // copySidecar itself can verify at runtime.

    it('calls cleanup when backend.put fails', async () => {
      const backendPut = vi.fn().mockRejectedValue(new Error('S3 down'));
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ put: backendPut } as any);

      await expect(
        (sut as any).copySidecar({ sourceAsset: { files: [s3Source] }, targetAsset: s3TargetAsset }),
      ).rejects.toThrow('S3 down');
      expect(cleanupSpy).toHaveBeenCalledOnce();
    });

    it('calls cleanup when storageRepository.copyFile fails', async () => {
      mocks.storage.copyFile.mockRejectedValue(new Error('disk full'));

      await expect(
        (sut as any).copySidecar({ sourceAsset: { files: [s3Source] }, targetAsset: diskTargetAsset }),
      ).rejects.toThrow('disk full');
      expect(cleanupSpy).toHaveBeenCalledOnce();
    });
  });

  describe('getAssetEdits', () => {
    it('should require asset read access', async () => {
      await expect(sut.getAssetEdits(authStub.admin, 'asset-1')).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should return asset edits', async () => {
      const assetId = newUuid();
      const edits = [{ id: newUuid(), action: AssetEditAction.Rotate, parameters: { angle: 90 } }];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.assetEdit.getAll.mockResolvedValue(edits as any);

      const result = await sut.getAssetEdits(authStub.admin, assetId);

      expect(result).toEqual({ assetId, edits });
      expect(mocks.assetEdit.getAll).toHaveBeenCalledWith(assetId);
    });
  });

  describe('deleteMetadataByKey', () => {
    it('should tell the owner about the deleted metadata', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.from().owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      await sut.deleteMetadataByKey(auth, asset.id, AssetMetadataKey.MobileApp);

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.asset(asset)] });
    });
  });

  describe('deleteBulkMetadata', () => {
    it('should tell the owner about the deleted metadata', async () => {
      const auth = AuthFactory.create();
      const [asset1, asset2] = [AssetFactory.create(), AssetFactory.create()];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset1.id, asset2.id]));

      await sut.deleteBulkMetadata(auth, {
        items: [
          { assetId: asset1.id, key: AssetMetadataKey.MobileApp },
          { assetId: asset2.id, key: AssetMetadataKey.MobileApp },
        ],
      });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.assets()] });
    });
  });

  describe('removeAssetEdits', () => {
    it('should tell the owner about the removed edits', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.from().owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.removeAssetEdits(auth, asset.id);

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.asset(asset)] });
    });
  });

  describe('editAsset', () => {
    it('should enforce crop first', async () => {
      await expect(
        sut.editAsset(authStub.admin, 'asset-1', {
          edits: [
            {
              action: AssetEditAction.Rotate,
              parameters: { angle: 90 },
            },
            {
              action: AssetEditAction.Crop,
              parameters: { x: 0, y: 0, width: 100, height: 100 },
            },
          ],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.assetEdit.replaceAll).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should tell the owner about the new edits', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.from({ type: AssetType.Image }).owner(auth.user).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/photos/image.jpg',
        originalFileName: 'image.jpg',
        exifImageWidth: 100,
        exifImageHeight: 100,
        orientation: null,
        projectionType: null,
      });
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.editAsset(auth, asset.id, { edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }] });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.asset(asset)] });
    });

    it('should require asset edit create access', async () => {
      await expect(
        sut.editAsset(authStub.admin, 'asset-1', {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is not found', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue(void 0);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is a video', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/video.mp4',
        originalFileName: 'video.mp4',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is a live photo', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: newUuid(),
        originalPath: '/data/image.jpg',
        originalFileName: 'image.jpg',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is a panorama', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/pano.jpg',
        originalFileName: 'pano.jpg',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: 'EQUIRECTANGULAR',
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is a GIF', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.gif',
        originalFileName: 'image.gif',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is an SVG', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.svg',
        originalFileName: 'image.svg',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset dimensions are not available', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.jpg',
        originalFileName: 'image.jpg',
        duration: null,
        exifImageWidth: null,
        exifImageHeight: null,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if crop parameters are out of bounds', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.jpg',
        originalFileName: 'image.jpg',
        duration: null,
        exifImageWidth: 100,
        exifImageHeight: 100,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Crop, parameters: { x: 50, y: 50, width: 100, height: 100 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should successfully edit an asset with a rotate action', async () => {
      const assetId = newUuid();
      const edits = [{ id: newUuid(), action: AssetEditAction.Rotate, parameters: { angle: 90 } }];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.jpg',
        originalFileName: 'image.jpg',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.assetEdit.replaceAll.mockResolvedValue(edits as any);

      const result = await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
      });

      expect(result).toEqual({ assetId, edits });
      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetEditThumbnailGeneration,
        data: { id: assetId },
      });
    });

    it('should successfully edit an asset with crop as first action', async () => {
      const assetId = newUuid();
      const editActions = [
        { action: AssetEditAction.Crop, parameters: { x: 10, y: 10, width: 50, height: 50 } },
        { action: AssetEditAction.Rotate, parameters: { angle: 90 } },
      ];
      const returnedEdits = editActions.map((e) => ({ id: newUuid(), ...e }));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/image.jpg',
        originalFileName: 'image.jpg',
        duration: null,
        exifImageWidth: 100,
        exifImageHeight: 100,
        orientation: null,
        projectionType: null,
      });
      mocks.assetEdit.replaceAll.mockResolvedValue(returnedEdits as any);

      const result = await sut.editAsset(authStub.admin, assetId, { edits: editActions as any });

      expect(result).toEqual({ assetId, edits: returnedEdits });
    });

    it('should accept trim on video assets', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [{}],
        format: {},
      } as any);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
      });

      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
    });

    it('should allow re-trimming wider than current trimmed duration using originalDuration', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      // Current duration is the trimmed duration (10s), not the original (30s)
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 10_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [{}],
        format: {},
      } as any);
      // Existing trim edit has originalDuration of 30s
      mocks.assetEdit.getAll.mockResolvedValue([
        {
          id: 'edit-1',
          action: AssetEditAction.Trim,
          parameters: { startTime: 10, endTime: 20, originalDuration: 30 },
        },
      ] as any);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      // Re-trim to 5-25 (wider than current 10s duration, but within original 30s)
      await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
      });

      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
    });

    it('should reject trim on image assets', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: '/data/library/photo.jpg',
        originalFileName: 'photo.jpg',
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 0, endTime: 10 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should reject trim with endTime exceeding duration', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [{}],
        format: {},
      } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 0, endTime: 60 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should reject mixed spatial and trim edits', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [
            { action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } },
            { action: AssetEditAction.Rotate, parameters: { angle: 90 } },
          ],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should accept trim on S3-backed videos and probe via a presigned url', async () => {
      const assetId = newUuid();
      const getReadableUrl = vi.fn().mockResolvedValue('https://bucket.s3/key?X-Amz-Signature=abc');
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ getReadableUrl } as any);

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: 'upload/admin/ab/cd/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      } as any);
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.assetEdit.replaceAll.mockResolvedValue([] as any);
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{}],
        audioStreams: [{}],
        format: {},
      } as any);

      await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
      });

      expect(getReadableUrl).toHaveBeenCalledWith('upload/admin/ab/cd/video.mp4');
      expect(mocks.media.probe).toHaveBeenCalledWith('https://bucket.s3/key?X-Amz-Signature=abc');
      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetEditThumbnailGeneration,
        data: { id: assetId },
      });

      vi.restoreAllMocks();
    });

    it('surfaces a generic error, never the presigned url, when the probe fails', async () => {
      const assetId = newUuid();
      const getReadableUrl = vi.fn().mockResolvedValue('https://bucket.s3/key?X-Amz-Signature=SECRET');
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ getReadableUrl } as any);

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: 'upload/admin/ab/cd/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      } as any);
      mocks.assetEdit.getAll.mockResolvedValue([]);
      // ffprobe echoes the input (the presigned url, with its signature) in its error message.
      mocks.media.probe.mockRejectedValue(new Error('https://bucket.s3/key?X-Amz-Signature=SECRET: Invalid data'));

      const error = await sut
        .editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
        })
        .catch((error_: unknown) => error_);

      expect(error).toBeInstanceOf(BadRequestException);
      expect((error as Error).message).not.toContain('X-Amz-Signature');

      vi.restoreAllMocks();
    });

    it('should reject trim on external library videos', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/mnt/external/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
        }),
      ).rejects.toThrow('Video trimming is not available for external library videos');
    });

    it('should reject trim on audio-only S3 files', async () => {
      const assetId = newUuid();
      const getReadableUrl = vi.fn().mockResolvedValue('https://bucket.s3/key?X-Amz-Signature=abc');
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'resolveBackendForKey').mockReturnValue({ getReadableUrl } as any);

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: 'upload/admin/ab/cd/audio.m4a',
        originalFileName: 'audio.m4a',
        duration: 180_000,
        exifImageWidth: null,
        exifImageHeight: null,
        orientation: null,
        projectionType: null,
      } as any);
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.media.probe.mockResolvedValue({ videoStreams: [], audioStreams: [{}], format: {} } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 10, endTime: 60 } }],
        }),
      ).rejects.toThrow('Cannot trim audio-only files');

      vi.restoreAllMocks();
    });

    it('should probe disk-backed videos by absolute path, without presigning', async () => {
      const assetId = newUuid();
      const { StorageService } = await import('src/services/storage.service.js');
      const resolveSpy = vi.spyOn(StorageService, 'resolveBackendForKey');

      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      } as any);
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.assetEdit.replaceAll.mockResolvedValue([] as any);
      mocks.media.probe.mockResolvedValue({ videoStreams: [{}], audioStreams: [{}], format: {} } as any);

      await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 5, endTime: 25 } }],
      });

      expect(mocks.media.probe).toHaveBeenCalledWith('/data/library/video.mp4');
      expect(resolveSpy).not.toHaveBeenCalled();

      vi.restoreAllMocks();
    });

    it('should reject trim on audio-only files', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/audio.mp3',
        originalFileName: 'audio.mp3',
        duration: 180_000,
        exifImageWidth: null,
        exifImageHeight: null,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [],
        audioStreams: [{}],
        format: {},
      } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 10, endTime: 60 } }],
        }),
      ).rejects.toThrow('Cannot trim audio-only files');
    });

    it('should reject trim on very short videos', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 1500,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [],
        format: {},
      } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 0, endTime: 1 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should reject full-duration trim (no-op)', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 30_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [],
        format: {},
      } as any);

      await expect(
        sut.editAsset(authStub.admin, assetId, {
          edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 0, endTime: 30 } }],
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should allow full-duration trim when undoing an existing trim', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      // Existing trim with originalDuration — user is dragging handles back to full range
      mocks.assetEdit.getAll.mockResolvedValue([
        {
          id: 'edit-1',
          action: AssetEditAction.Trim,
          parameters: { startTime: 10, endTime: 20, originalDuration: 30 },
        },
      ] as any);
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Video,
        livePhotoVideoId: null,
        originalPath: '/data/library/video.mp4',
        originalFileName: 'video.mp4',
        duration: 10_000,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.media.probe.mockResolvedValue({
        videoStreams: [{ width: 1920, height: 1080 }],
        audioStreams: [{}],
        format: {},
      } as any);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      // Full-range trim (start=0, end=originalDuration) should succeed when undoing
      await sut.editAsset(authStub.admin, assetId, {
        edits: [{ action: AssetEditAction.Trim, parameters: { startTime: 0, endTime: 30 } }],
      });

      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
    });
  });

  describe('removeAssetEdits', () => {
    it('should require asset edit delete access', async () => {
      await expect(sut.removeAssetEdits(authStub.admin, 'asset-1')).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should throw if asset is not found', async () => {
      const assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.asset.getById.mockResolvedValue(void 0);

      await expect(sut.removeAssetEdits(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should remove asset edits and queue thumbnail generation', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.removeAssetEdits(authStub.admin, asset.id);

      expect(mocks.assetEdit.replaceAll).toHaveBeenCalledWith(asset.id, []);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetEditThumbnailGeneration,
        data: { id: asset.id },
      });
    });

    it('should restore original duration when removing trim edits', async () => {
      const asset = AssetFactory.create({ type: AssetType.Video });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.assetEdit.getAll.mockResolvedValue([
        {
          id: newUuid(),
          action: AssetEditAction.Trim,
          parameters: { startTime: 5, endTime: 25, originalDuration: 30 } as any,
        },
      ]);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.removeAssetEdits(authStub.admin, asset.id);

      expect(mocks.asset.update).toHaveBeenCalledWith({
        id: asset.id,
        duration: 30_000,
      });
      expect(mocks.assetEdit.replaceAll).toHaveBeenCalledWith(asset.id, []);
    });

    it('should handle missing originalDuration gracefully on undo', async () => {
      const asset = AssetFactory.create({ type: AssetType.Video });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.assetEdit.getAll.mockResolvedValue([
        {
          id: newUuid(),
          action: AssetEditAction.Trim,
          parameters: { startTime: 5, endTime: 25 },
        },
      ]);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.removeAssetEdits(authStub.admin, asset.id);

      // Should not crash, should not update duration
      expect(mocks.asset.update).not.toHaveBeenCalled();
      expect(mocks.assetEdit.replaceAll).toHaveBeenCalledWith(asset.id, []);
    });

    it('should not update duration when removing non-trim edits', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(asset as any);
      mocks.assetEdit.getAll.mockResolvedValue([
        { id: newUuid(), action: AssetEditAction.Rotate, parameters: { angle: 90 } },
      ]);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.removeAssetEdits(authStub.admin, asset.id);

      expect(mocks.asset.update).not.toHaveBeenCalled();
    });
  });

  describe('asset edits — space editor access (#734)', () => {
    it('S-15: a space member can read the edits of a member asset (via AssetRead, not AssetEditGet)', async () => {
      // getAssetEdits gates per-asset on Permission.AssetRead, not AssetEditGet — AssetRead's
      // space arm is checkSpaceAccess, which admits any space member regardless of role. This
      // does NOT exercise the AssetEditGet widening above (that case is unreachable from any
      // current call site); do not "fix" this back to mocking checkSpaceEditAccess.
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.assetEdit.getAll.mockResolvedValue([]);

      await expect(sut.getAssetEdits(auth, asset.id)).resolves.toEqual({ assetId: asset.id, edits: [] });
    });

    it('S-16: allows a space editor to WRITE edits on a member asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ type: AssetType.Image });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getForEdit.mockResolvedValue({
        type: AssetType.Image,
        livePhotoVideoId: null,
        originalPath: asset.originalPath,
        originalFileName: asset.originalFileName,
        duration: null,
        exifImageWidth: 1920,
        exifImageHeight: 1080,
        orientation: null,
        projectionType: null,
      });
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await sut.editAsset(auth, asset.id, {
        edits: [{ action: AssetEditAction.Rotate, parameters: { angle: 90 } }],
      } as AssetEditsCreateDto);

      expect(mocks.assetEdit.replaceAll).toHaveBeenCalled();
    });

    it('S-18: allows a space editor to REVERT edits on a member asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.assetEdit.getAll.mockResolvedValue([]);
      mocks.assetEdit.replaceAll.mockResolvedValue([]);

      await expect(sut.removeAssetEdits(auth, asset.id)).resolves.not.toThrow();
    });

    it('S-19: still rejects an asset the caller has no space-edit access to', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set());

      await expect(sut.editAsset(auth, asset.id, { edits: [] } as AssetEditsCreateDto)).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('S-45: allows a space editor to upsert asset metadata on a member asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.upsertMetadata.mockResolvedValue([]);

      await expect(sut.upsertMetadata(auth, asset.id, { items: [] })).resolves.not.toThrow();
    });
  });

  describe('canEdit / editable (#734)', () => {
    it('S-29: sets canEdit true for a space editor viewing a member asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      // AssetRead's space arm is checkSpaceAccess (any space member, not just editors) — this is what
      // lets a space editor read the asset at all before the AssetUpdate check below decides canEdit.
      // The brief's original mock omitted this and the test 400ed on the read gate before ever reaching
      // canEdit; see also S-15's comment on the same checkSpaceAccess-vs-checkSpaceEditAccess split.
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = (await sut.get(auth, asset.id)) as AssetResponseDto;

      expect(result.canEdit).toBe(true);
    });

    it('S-30: sets canEdit false when the caller has no edit access', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      // Read access via space membership (see S-29's comment), but no edit access — the caller can see
      // the asset but canEdit must resolve false.
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set());
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(void 0 as any);

      const result = (await sut.get(auth, asset.id)) as AssetResponseDto;

      expect(result.canEdit).toBe(false);
    });

    it('S-32: mapAsset (the list-endpoint mapper) never carries a canEdit key — the N+1 guard', () => {
      // canEdit is resolved once in get(), never inside mapAsset itself (see the comment above the
      // call site in asset.service.ts): mapAsset has no AuthDto and feeds list endpoints, where
      // resolving edit access per asset would be an N+1 access check. `in`, not `.toBe(false)` — see
      // S-14's comment on why absence and `false` are different signals to the client.
      const result = mapAsset(getForAsset(AssetFactory.create()));

      expect('canEdit' in result).toBe(false);
    });

    it('S-14: never sets canEdit for a shared-link caller (showExif: true)', async () => {
      // showExif: true takes the non-stripMetadata path through mapAsset, so this exercises the
      // `if (!auth.sharedLink)` guard directly — showExif: false would return early via the
      // stripMetadata branch and never reach the guard, proving less. Absence is asserted with
      // `in`, not `.toBe(false)`: `canEdit: false` and "no canEdit" are different signals to the
      // client (the web falls back to its own derivation only when the field is absent), so a
      // `=== false` assertion would pass even if the guard were deleted and canEdit resolved false
      // by accident.
      const asset = AssetFactory.create();
      mocks.access.asset.checkSharedLinkAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));

      const result = await sut.get(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink!, showExif: true } },
        asset.id,
      );

      expect('canEdit' in result).toBe(false);
    });

    it('S-33: returns only the editable subset', async () => {
      const auth = AuthFactory.create();
      const mine = newUuid();
      const editable = newUuid();
      const forbidden = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([mine]));
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([editable]));

      const result = await sut.getEditable(auth, { assetIds: [mine, editable, forbidden] });

      expect(new Set(result.editableAssetIds)).toEqual(new Set([mine, editable]));
    });

    it('S-34: handles an empty request without error', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set());

      await expect(sut.getEditable(auth, { assetIds: [] })).resolves.toEqual({ editableAssetIds: [] });
    });

    it('S-35: silently excludes an unknown id rather than 404ing', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set());

      await expect(sut.getEditable(auth, { assetIds: [newUuid()] })).resolves.toEqual({ editableAssetIds: [] });
    });
  });

  describe('cross-owner edit attribution (#734)', () => {
    it('S-37: logs one activity row when an editor edits a member asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);
      // v3.2.0: `update()` now answers with `this.get(auth, id)` rather than mapping the written
      // row, so the response path re-checks AssetRead and resolves the space's people. A space
      // editor genuinely holds that read through `checkSpaceAccess`, so grant it here — without it
      // the fixture denies the actor a read they really have and the test never reaches its
      // assertion.
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(new Map());

      await sut.update(auth, asset.id, { description: 'fixed' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-1', userId: auth.user.id, type: SharedSpaceActivityType.AssetEdit }),
      );
    });

    it('S-38: logs nothing when the owner edits their own asset', async () => {
      const asset = AssetFactory.create();
      const auth = AuthFactory.create({ id: asset.ownerId });
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));
      // Deliberately mocked to resolve a real space, even though the correct implementation never
      // reaches this call for an owned asset: findSpaceForAssetAndUser is a strict automock, so
      // leaving it unconfigured would let a mutant that skips the ownership gate throw its way into
      // the same silent catch this test is trying to prove doesn't fire — passing for the wrong
      // reason. Mocking it to succeed makes the assertion below actually exercise the gate.
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);

      await sut.update(auth, asset.id, { description: 'mine' });

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('S-40: logs nothing, and does not throw, when no space contains the asset', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue(null as any);
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));

      await expect(sut.update(auth, asset.id, { description: 'x' })).resolves.toBeDefined();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('S-41: a failing logActivity must not fail the edit', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue(getForAsset(asset));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.sharedSpace.logActivity.mockRejectedValue(new Error('activity insert failed'));
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedSpace.findSpacePersonsByLinkedPersonIds.mockResolvedValue(new Map());

      await expect(sut.update(auth, asset.id, { description: 'x' })).resolves.toBeDefined();
    });

    it('S-46: groups a bulk edit by space — one row per space, none for spaceless assets', async () => {
      const auth = AuthFactory.create();
      const inA1 = newUuid();
      const inA2 = newUuid();
      const inB = newUuid();
      const nowhere = newUuid();
      const ids = [inA1, inA2, inB, nowhere];
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(ids));
      // No getByIds mock: logCrossOwnerEdit derives cross-owner from the pure owner arm
      // (checkOwnerAccess above returning empty) rather than fetching asset rows.
      mocks.sharedSpace.findSpaceForAssetAndUser.mockImplementation((assetId: string) =>
        Promise.resolve(
          (assetId === inB ? { spaceId: 'space-b' } : assetId === nowhere ? null : { spaceId: 'space-a' }) as any,
        ),
      );
      // logActivity is a strict automock: without a resolved value, the first call throws and
      // (correctly, per logCrossOwnerEdit's single whole-method try/catch) aborts the loop before
      // the second space's row is ever written, which masks the very grouping behaviour this test
      // exists to prove. Configure it to succeed like every other repository call here.
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateAll(auth, { ids, description: 'bulk' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledTimes(2);
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-a', data: expect.objectContaining({ count: 2 }) }),
      );
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-b', data: expect.objectContaining({ count: 1 }) }),
      );
    });

    it('S-52: caps space resolution at MAX_ATTRIBUTION_ASSETS cross-owner ids and marks the row truncated', async () => {
      const auth = AuthFactory.create();
      // Mirrors MAX_ATTRIBUTION_ASSETS in asset.service.ts — this pins the cap's VALUE together
      // with its enforcement, so a change to the constant must update this test too.
      const CAP = 500;
      const ids = Array.from({ length: CAP + 1 }, () => newUuid());
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(ids));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateAll(auth, { ids, description: 'bulk' });

      // At most CAP queries — one over the cap would mean the amplification this fix closes is back.
      expect(mocks.sharedSpace.findSpaceForAssetAndUser).toHaveBeenCalledTimes(CAP);
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-1', data: expect.objectContaining({ count: CAP, truncated: true }) }),
      );
    });

    it('S-53: a bulk edit under the cap resolves every cross-owner id and never sets truncated', async () => {
      const auth = AuthFactory.create();
      const ids = Array.from({ length: 10 }, () => newUuid());
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkSpaceEditAccess.mockResolvedValue(new Set(ids));
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateAll(auth, { ids, description: 'bulk' });

      expect(mocks.sharedSpace.findSpaceForAssetAndUser).toHaveBeenCalledTimes(10);
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledTimes(1);
      const [[{ data }]] = mocks.sharedSpace.logActivity.mock.calls;
      expect(data).toMatchObject({ count: 10 });
      expect(Object.hasOwn(data as object, 'truncated')).toBe(false);
    });

    it('S-47: an owner locking their own space asset does not log a cross-owner edit', async () => {
      // Pins the review-caught #734 regression: checkOwnerAccess filters out a Locked row when
      // hasElevatedPermission is falsy (e.g. any API-key session). The rbac-3 guard runs BEFORE the
      // write, on the still-Timeline row, so it correctly sees the caller as owner (calls #1 and #2
      // below). If logCrossOwnerEdit ran unguarded AFTER the write, its OWN checkOwnerAccess call
      // would read the now-Locked row back as not-owned (call #3) and misclassify the owner's own
      // lock as a cross-owner edit — this is what the skip in update() must prevent.
      const asset = AssetFactory.create();
      const auth = AuthFactory.create({ id: asset.ownerId });
      mocks.access.asset.checkOwnerAccess
        .mockResolvedValueOnce(new Set([asset.id])) // requireAccess(AssetUpdate): Timeline, owned
        .mockResolvedValueOnce(new Set([asset.id])) // rbac-3 guard: Timeline, owned
        .mockResolvedValueOnce(new Set()); // would-be post-write logCrossOwnerEdit check: Locked, not-owned
      // v3.2.0: the response is now `this.get(auth, id)`, which re-checks AssetRead AFTER the write.
      // Granted through the space arm on purpose: it leaves the checkOwnerAccess sequence above
      // untouched, so a mutant that runs logCrossOwnerEdit still consumes the not-owned third value.
      mocks.access.asset.checkSpaceAccess.mockResolvedValue(new Set([asset.id]));
      mocks.asset.getById.mockResolvedValue(getForAsset(asset));
      mocks.asset.update.mockResolvedValue({ ...getForAsset(asset), visibility: AssetVisibility.Locked });
      mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId: 'space-1' } as any);

      await sut.update(auth, asset.id, { visibility: AssetVisibility.Locked });

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });
  });
});
