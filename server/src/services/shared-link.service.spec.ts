import { BadRequestException, ForbiddenException, UnauthorizedException } from '@nestjs/common';
import { AssetIdErrorReason } from 'src/dtos/asset-ids.response.dto.js';
import { mapSharedLink } from 'src/dtos/shared-link.dto.js';
import { AlbumUserRole, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import { Resource } from 'src/resource-paths.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { AlbumFactory } from 'test/factories/album.factory.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { SharedLinkFactory } from 'test/factories/shared-link.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { sharedLinkStub } from 'test/fixtures/shared-link.stub.js';
import { getForSharedLink } from 'test/mappers.js';
import { factory, newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

// Seeds a link whose single asset belongs to SOMEONE ELSE — the shape #1018 made reachable on a
// public link. Module scope so `unicorn/consistent-function-scoping` stays satisfied.
const seedPublicLinkWithContributedAsset = (mocks: ServiceMocks) => {
  const contributed = AssetFactory.from({ ownerId: newUuid() }).exif().build();
  const link = SharedLinkFactory.from({ userId: authStub.adminSharedLink.user.id })
    .asset(contributed, (builder) => builder.exif())
    .build();
  mocks.sharedLink.get.mockResolvedValue(getForSharedLink(link) as never);
  return { contributed };
};

describe(SharedLinkService.name, () => {
  let sut: SharedLinkService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SharedLinkService));
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('getAll', () => {
    it('should return all shared links for a user', async () => {
      const [sharedLink1, sharedLink2] = [SharedLinkFactory.create(), SharedLinkFactory.create()];
      mocks.sharedLink.getAll.mockResolvedValue([getForSharedLink(sharedLink1), getForSharedLink(sharedLink2)]);
      await expect(sut.getAll(authStub.user1, {})).resolves.toEqual(
        [getForSharedLink(sharedLink1), getForSharedLink(sharedLink2)].map((link) =>
          mapSharedLink(link, { auth: authStub.user1 }),
        ),
      );
      expect(mocks.sharedLink.getAll).toHaveBeenCalledWith({ userId: authStub.user1.user.id });
    });

    it('should pass id filter to getAll', async () => {
      mocks.sharedLink.getAll.mockResolvedValue([sharedLinkStub.valid] as any);

      await sut.getAll(authStub.user1, { id: 'link-id' });

      expect(mocks.sharedLink.getAll).toHaveBeenCalledWith({ userId: authStub.user1.user.id, id: 'link-id' });
    });

    it('should pass albumId filter to getAll', async () => {
      mocks.sharedLink.getAll.mockResolvedValue([sharedLinkStub.valid] as any);

      await sut.getAll(authStub.user1, { albumId: 'album-id' });

      expect(mocks.sharedLink.getAll).toHaveBeenCalledWith({ userId: authStub.user1.user.id, albumId: 'album-id' });
    });
  });

  describe('login', () => {
    it('should throw ForbiddenException when not a shared link', async () => {
      await expect(sut.login(authStub.admin, { password: 'test' })).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should throw BadRequestException when shared link is not password protected', async () => {
      mocks.sharedLink.get.mockResolvedValue({ ...sharedLinkStub.valid, password: null } as any);

      await expect(sut.login(authStub.adminSharedLink, { password: 'test' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
    });

    it('should throw UnauthorizedException for invalid password', async () => {
      mocks.sharedLink.get.mockResolvedValue({ ...sharedLinkStub.individual, password: 'correct-password' } as any);

      await expect(sut.login(authStub.adminSharedLink, { password: 'wrong-password' })).rejects.toBeInstanceOf(
        UnauthorizedException,
      );
    });

    it('should return shared link and token for valid password', async () => {
      const sharedLink = { ...sharedLinkStub.individual, password: 'correct-password' };
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);
      mocks.crypto.hashSha256.mockReturnValue(Buffer.from('hashed-token'));

      const result = await sut.login(authStub.adminSharedLink, { password: 'correct-password' });

      expect(result).toHaveProperty('sharedLink');
      expect(result).toHaveProperty('token');
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(
        authStub.adminSharedLink.user.id,
        authStub.adminSharedLink.sharedLink?.id,
      );
    });
  });

  describe('getMine', () => {
    it('should only work for a public user', async () => {
      await expect(sut.getMine(authStub.admin, [])).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedLink.get).not.toHaveBeenCalled();
    });

    it('should return the shared link for the public user', async () => {
      const authDto = authStub.adminSharedLink;
      const sharedLink = SharedLinkFactory.create();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      await expect(sut.getMine(authDto, [])).resolves.toEqual(
        mapSharedLink(getForSharedLink(sharedLink), { auth: authDto }),
      );
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authDto.user.id, authDto.sharedLink?.id);
    });

    it('should not return metadata', async () => {
      const authDto = factory.auth({
        sharedLink: {
          showExif: false,
          allowDownload: true,
          allowUpload: true,
        },
      });
      mocks.sharedLink.get.mockResolvedValue(
        getForSharedLink(
          SharedLinkFactory.from({ showExif: false })
            .asset({}, (builder) => builder.exif())
            .build(),
        ),
      );
      const response = await sut.getMine(authDto, []);
      expect(response.assets[0]).toMatchObject({ hasMetadata: false });
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authDto.user.id, authDto.sharedLink?.id);
    });

    it('should not return album users', async () => {
      const authDto = authStub.adminSharedLink;
      const sharedLink = SharedLinkFactory.from()
        .album({}, (builder) => builder.albumUser())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.album.getMetadataForIds.mockResolvedValue([]);

      const response = await sut.getMine(authDto, []);

      expect(sharedLink.album?.albumUsers.length).toBeGreaterThan(0);
      expect(response.album).toMatchObject({ id: sharedLink.album!.id, albumUsers: [], shared: true });
    });

    it('should throw an error for a request without a shared link auth token', async () => {
      const authDto = authStub.adminSharedLink;
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.passwordRequired);
      await expect(sut.getMine(authDto, [])).rejects.toBeInstanceOf(UnauthorizedException);
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authDto.user.id, authDto.sharedLink?.id);
    });

    it('should accept a valid shared link auth token', async () => {
      const sharedLink = SharedLinkFactory.create({ password: '123' });
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      const secret = Buffer.from('auth-token-123');
      mocks.crypto.hashSha256.mockReturnValue(secret);
      await expect(sut.getMine(authStub.adminSharedLink, [secret.toString('base64')])).resolves.toBeDefined();
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(
        authStub.adminSharedLink.user.id,
        authStub.adminSharedLink.sharedLink?.id,
      );
    });

    it('should throw UnauthorizedException for invalid token on password-protected link', async () => {
      mocks.sharedLink.get.mockResolvedValue({ ...sharedLinkStub.individual, password: '123' } as any);
      const secret = Buffer.from('auth-token-123');
      mocks.crypto.hashSha256.mockReturnValue(secret);

      await expect(sut.getMine(authStub.adminSharedLink, ['invalid-token'])).rejects.toBeInstanceOf(
        UnauthorizedException,
      );
    });
  });

  // #1018: a link can now carry photos its creator does not own, so the payload an ANONYMOUS
  // visitor receives must not name the people behind them. Before this feature an individual link
  // only ever held the creator's own assets, so a third party's user id was never reachable here.
  describe('public payload redaction (#1018)', () => {
    it('does not name the owner of an asset in the link a visitor fetches', async () => {
      seedPublicLinkWithContributedAsset(mocks);

      const result = await sut.getMine(authStub.adminSharedLink, []);

      for (const asset of result.assets) {
        expect(asset).not.toHaveProperty('ownerId');
      }
    });

    it('does not tell a visitor which space the link came from', async () => {
      seedPublicLinkWithContributedAsset(mocks);

      const result = await sut.getMine(authStub.adminSharedLink, []);

      expect(result).not.toHaveProperty('spaceId');
    });

    it('redacts the same way on the password-login response', async () => {
      const contributed = AssetFactory.from({ ownerId: newUuid() }).exif().build();
      const link = SharedLinkFactory.from({
        userId: authStub.adminSharedLink.user.id,
        password: 'correct-password',
      })
        .asset(contributed, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(link) as never);
      mocks.crypto.hashSha256.mockReturnValue(Buffer.from('hashed-token'));

      const { sharedLink } = await sut.login(authStub.adminSharedLink, { password: 'correct-password' });

      for (const asset of sharedLink.assets) {
        expect(asset).not.toHaveProperty('ownerId');
      }
    });
  });

  describe('get', () => {
    it('should throw an error for an invalid shared link', async () => {
      mocks.sharedLink.get.mockResolvedValue(void 0);

      await expect(sut.get(authStub.user1, 'missing-id')).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, 'missing-id');
      expect(mocks.sharedLink.update).not.toHaveBeenCalled();
    });

    it('should get a shared link by id', async () => {
      const sharedLink = SharedLinkFactory.create();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      await expect(sut.get(authStub.user1, sharedLink.id)).resolves.toEqual(
        mapSharedLink(getForSharedLink(sharedLink), { auth: authStub.user1 }),
      );
      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, sharedLink.id);
    });
  });

  describe('create', () => {
    it('should not allow an album shared link without an albumId', async () => {
      await expect(sut.create(authStub.admin, { type: SharedLinkType.Album, assetIds: [] })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should not allow non-owners to create album shared links', async () => {
      await expect(
        sut.create(authStub.admin, { type: SharedLinkType.Album, assetIds: [], albumId: 'album-1' }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should not allow individual shared links with no assets', async () => {
      await expect(
        sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [] }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should require asset ownership to make an individual shared link', async () => {
      await expect(
        sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: ['asset-1'] }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should create an album shared link', async () => {
      const album = AlbumFactory.from().asset().build();
      const sharedLink = SharedLinkFactory.from().album(album).build();
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([album.id]));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.create(authStub.admin, { type: SharedLinkType.Album, albumId: album.id });

      expect(mocks.access.album.checkOwnerAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set([album.id]));
      expect(mocks.sharedLink.create).toHaveBeenCalledWith({
        type: SharedLinkType.Album,
        userId: authStub.admin.user.id,
        albumId: album.id,
        allowDownload: true,
        allowUpload: false,
        description: null,
        expiresAt: null,
        slug: null,
        showExif: true,
        key: Buffer.from('random-bytes', 'utf8'),
        spaceId: null,
      });
    });

    it('should create an individual shared link', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from()
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.create(authStub.admin, {
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
        showMetadata: true,
        allowDownload: true,
        allowUpload: true,
      });

      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith(
        authStub.admin.user.id,
        new Set([asset.id]),
        false,
      );
      expect(mocks.sharedLink.create).toHaveBeenCalledWith({
        type: SharedLinkType.Individual,
        userId: authStub.admin.user.id,
        albumId: null,
        allowDownload: true,
        slug: null,
        allowUpload: true,
        assetIds: [asset.id],
        description: null,
        expiresAt: null,
        showExif: true,
        key: Buffer.from('random-bytes', 'utf8'),
        spaceId: null,
      });
    });

    // #1018: a share link made from inside a space covers what the SPACE shows, not just what the
    // link creator owns. Gated on the space Owner/Editor role (the #764 rule) and tethered to the
    // space, so the link stops serving a contribution the moment it leaves the space.
    describe('from a space (#1018)', () => {
      const spaceId = newUuid();
      const assetId = newUuid();

      it('should let a space editor share an asset contributed by another member', async () => {
        const asset = AssetFactory.create();
        const sharedLink = SharedLinkFactory.from()
          .asset(asset, (builder) => builder.exif())
          .build();
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Editor } as any);
        mocks.access.spaceAsset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
        mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

        await sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [asset.id], spaceId });

        expect(mocks.access.spaceAsset.checkSpaceAccessForSpace).toHaveBeenCalledWith(
          authStub.admin.user.id,
          spaceId,
          new Set([asset.id]),
        );
        expect(mocks.sharedLink.create).toHaveBeenCalledWith(expect.objectContaining({ spaceId }));
      });

      it('should not consult the owner-only share permission when a space is given', async () => {
        const asset = AssetFactory.create();
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Editor } as any);
        mocks.access.spaceAsset.checkSpaceAccessForSpace.mockResolvedValue(new Set([asset.id]));
        mocks.sharedLink.create.mockResolvedValue(getForSharedLink(SharedLinkFactory.create()));

        await sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [asset.id], spaceId });

        expect(mocks.access.asset.checkOwnerAccess).not.toHaveBeenCalled();
      });

      it('should reject a space viewer before looking the assets up', async () => {
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Viewer } as any);
        // Deliberately permissive — the role gate, not the asset lookup, has to be what rejects.
        mocks.access.spaceAsset.checkSpaceAccessForSpace.mockResolvedValue(new Set([assetId]));

        await expect(
          sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [assetId], spaceId }),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.access.spaceAsset.checkSpaceAccessForSpace).not.toHaveBeenCalled();
        expect(mocks.sharedLink.create).not.toHaveBeenCalled();
      });

      it('should reject a non-member before looking the assets up', async () => {
        mocks.sharedSpace.getMember.mockResolvedValue(undefined as never);
        mocks.access.spaceAsset.checkSpaceAccessForSpace.mockResolvedValue(new Set([assetId]));

        await expect(
          sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [assetId], spaceId }),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.access.spaceAsset.checkSpaceAccessForSpace).not.toHaveBeenCalled();
        expect(mocks.sharedLink.create).not.toHaveBeenCalled();
      });

      it('should reject an asset that is not visible in the space', async () => {
        const [inSpace, outsideSpace] = [newUuid(), newUuid()];
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Owner } as any);
        mocks.access.spaceAsset.checkSpaceAccessForSpace.mockResolvedValue(new Set([inSpace]));

        await expect(
          sut.create(authStub.admin, {
            type: SharedLinkType.Individual,
            assetIds: [inSpace, outsideSpace],
            spaceId,
          }),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedLink.create).not.toHaveBeenCalled();
      });

      it('should let a space editor share an album linked to the space', async () => {
        const album = AlbumFactory.from().asset().build();
        const sharedLink = SharedLinkFactory.from().album(album).build();
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Editor } as any);
        mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([spaceId]);
        mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

        await sut.create(authStub.admin, { type: SharedLinkType.Album, albumId: album.id, spaceId });

        expect(mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum).toHaveBeenCalledWith(album.id, authStub.admin.user.id);
        expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
        expect(mocks.sharedLink.create).toHaveBeenCalledWith(expect.objectContaining({ spaceId, albumId: album.id }));
      });

      it('should reject an album linked only to a different space', async () => {
        const otherSpaceId = newUuid();
        mocks.sharedSpace.getMember.mockResolvedValue({ role: SharedSpaceRole.Editor } as any);
        // Linked somewhere, just not to the space the link claims to come from.
        mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([otherSpaceId]);

        await expect(
          sut.create(authStub.admin, { type: SharedLinkType.Album, albumId: newUuid(), spaceId }),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedLink.create).not.toHaveBeenCalled();
      });

      it('should store no space on a link created outside a space', async () => {
        const asset = AssetFactory.create();
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
        mocks.sharedLink.create.mockResolvedValue(getForSharedLink(SharedLinkFactory.create()));

        await sut.create(authStub.admin, { type: SharedLinkType.Individual, assetIds: [asset.id] });

        expect(mocks.sharedSpace.getMember).not.toHaveBeenCalled();
        expect(mocks.sharedLink.create).toHaveBeenCalledWith(expect.objectContaining({ spaceId: null }));
      });
    });

    it('should create a shared link with allowDownload set to false when showMetadata is false', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from({ allowDownload: false })
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.create(authStub.admin, {
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
        showMetadata: false,
        allowDownload: true,
        allowUpload: true,
      });

      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith(
        authStub.admin.user.id,
        new Set([asset.id]),
        false,
      );
      expect(mocks.sharedLink.create).toHaveBeenCalledWith({
        type: SharedLinkType.Individual,
        userId: authStub.admin.user.id,
        albumId: null,
        allowDownload: false,
        allowUpload: true,
        assetIds: [asset.id],
        description: null,
        expiresAt: null,
        showExif: false,
        slug: null,
        key: Buffer.from('random-bytes', 'utf8'),
        spaceId: null,
      });
    });

    it('should create a shared link with custom description and expiry', async () => {
      const asset = AssetFactory.create();
      const expiresAt = new Date('2025-12-31');
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedLink.create.mockResolvedValue(sharedLinkStub.individual as any);

      await sut.create(authStub.admin, {
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
        description: 'My shared photos',
        expiresAt: expiresAt.toISOString() as any,
      });

      expect(mocks.sharedLink.create).toHaveBeenCalledWith(
        expect.objectContaining({
          description: 'My shared photos',
          expiresAt: expiresAt.toISOString(),
        }),
      );
    });

    it('should create a shared link with a password', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedLink.create.mockResolvedValue(sharedLinkStub.individual as any);

      await sut.create(authStub.admin, {
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
        password: 'secret123',
      });

      expect(mocks.sharedLink.create).toHaveBeenCalledWith(expect.objectContaining({ password: 'secret123' }));
    });

    it('should throw BadRequestException for duplicate slug', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      const error = new Error('duplicate slug');
      (error as any).constraint_name = 'shared_link_slug_uq';
      mocks.sharedLink.create.mockRejectedValue(error);

      await expect(
        sut.create(authStub.admin, {
          type: SharedLinkType.Individual,
          assetIds: [asset.id],
          slug: 'duplicate-slug',
        }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should rethrow unknown errors', async () => {
      const asset = AssetFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      const error = new Error('unknown error');
      mocks.sharedLink.create.mockRejectedValue(error);

      await expect(
        sut.create(authStub.admin, {
          type: SharedLinkType.Individual,
          assetIds: [asset.id],
        }),
      ).rejects.toThrow('unknown error');
    });

    it('should tell the link owner and the album users about a new album link', async () => {
      const editor = UserFactory.create();
      const album = AlbumFactory.from().albumUser({ userId: editor.id, role: AlbumUserRole.Editor }).build();
      const { user: owner } = album.albumUsers.find(({ role }) => role === AlbumUserRole.Owner)!;
      const sharedLink = SharedLinkFactory.from({ userId: owner.id, albumId: album.id }).album(album).build();
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([album.id]));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.album.getUserIds.mockResolvedValue([owner.id, editor.id]);

      await sut.create(AuthFactory.create(owner), { type: SharedLinkType.Album, albumId: album.id });

      expectResourceEvents(
        mocks,
        { userIds: [owner.id], changed: [Resource.sharedLinks()] },
        { userIds: [owner.id, editor.id], changed: [Resource.album(album), Resource.albumStatistics()] },
      );
    });

    it('should tell only the link owner about a new individual link', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ ownerId: auth.user.id });
      const sharedLink = SharedLinkFactory.from({ userId: auth.user.id })
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.create(auth, { type: SharedLinkType.Individual, assetIds: [asset.id] });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.sharedLinks()] });
    });
  });

  describe('update', () => {
    it('should throw an error for an invalid shared link', async () => {
      mocks.sharedLink.get.mockResolvedValue(void 0);

      await expect(sut.update(authStub.user1, 'missing-id', {})).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, 'missing-id');
      expect(mocks.sharedLink.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should update a shared link', async () => {
      const sharedLink = SharedLinkFactory.create();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.update(authStub.user1, sharedLinkStub.valid.id, { allowDownload: false });

      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, sharedLinkStub.valid.id);
      expect(mocks.sharedLink.update).toHaveBeenCalledWith({
        id: sharedLinkStub.valid.id,
        slug: null,
        userId: authStub.user1.user.id,
        allowDownload: false,
      });
    });

    it('should update shared link with showMetadata', async () => {
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.valid as any);
      mocks.sharedLink.update.mockResolvedValue(sharedLinkStub.valid as any);

      await sut.update(authStub.user1, sharedLinkStub.valid.id, { showMetadata: false });

      expect(mocks.sharedLink.update).toHaveBeenCalledWith(expect.objectContaining({ showExif: false }));
    });

    it('should update shared link with password', async () => {
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.valid as any);
      mocks.sharedLink.update.mockResolvedValue(sharedLinkStub.valid as any);

      await sut.update(authStub.user1, sharedLinkStub.valid.id, { password: 'new-password' });

      expect(mocks.sharedLink.update).toHaveBeenCalledWith(expect.objectContaining({ password: 'new-password' }));
    });

    it('should update shared link description', async () => {
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.valid as any);
      mocks.sharedLink.update.mockResolvedValue(sharedLinkStub.valid as any);

      await sut.update(authStub.user1, sharedLinkStub.valid.id, { description: 'Updated description' });

      expect(mocks.sharedLink.update).toHaveBeenCalledWith(
        expect.objectContaining({ description: 'Updated description' }),
      );
    });

    it('should throw BadRequestException for duplicate slug on update', async () => {
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.valid as any);
      const error = new Error('duplicate slug');
      (error as any).constraint_name = 'shared_link_slug_uq';
      mocks.sharedLink.update.mockRejectedValue(error);

      await expect(
        sut.update(authStub.user1, sharedLinkStub.valid.id, { slug: 'duplicate-slug' }),
      ).rejects.toBeInstanceOf(BadRequestException);
    });

    it('should rethrow unknown errors on update', async () => {
      mocks.sharedLink.get.mockResolvedValue(sharedLinkStub.valid as any);
      const error = new Error('unknown error');
      mocks.sharedLink.update.mockRejectedValue(error);

      await expect(sut.update(authStub.user1, sharedLinkStub.valid.id, {})).rejects.toThrow('unknown error');
    });

    it('should tell only the link owner', async () => {
      const auth = AuthFactory.create();
      const sharedLink = SharedLinkFactory.create({ userId: auth.user.id });
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));

      await sut.update(auth, sharedLink.id, { allowDownload: false });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.sharedLink(sharedLink)] });
    });
  });

  describe('remove', () => {
    it('should throw an error for an invalid shared link', async () => {
      mocks.sharedLink.get.mockResolvedValue(void 0);

      await expect(sut.remove(authStub.user1, 'missing-id')).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, 'missing-id');
      expect(mocks.sharedLink.update).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should remove a key', async () => {
      const sharedLink = SharedLinkFactory.create();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.remove.mockResolvedValue();

      await sut.remove(authStub.user1, sharedLink.id);

      expect(mocks.sharedLink.get).toHaveBeenCalledWith(authStub.user1.user.id, sharedLink.id);
      expect(mocks.sharedLink.remove).toHaveBeenCalledWith(sharedLink.id);
    });

    it('should tell only the link owner about a removed individual link', async () => {
      const auth = AuthFactory.create();
      const sharedLink = SharedLinkFactory.create({ userId: auth.user.id });
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.remove.mockResolvedValue();

      await sut.remove(auth, sharedLink.id);

      expectResourceEvents(mocks, { userIds: [auth.user.id], deleted: [Resource.sharedLink(sharedLink)] });
    });

    it('should tell the link owner and the album users about a removed album link', async () => {
      const editor = UserFactory.create();
      const album = AlbumFactory.from().albumUser({ userId: editor.id, role: AlbumUserRole.Editor }).build();
      const { user: owner } = album.albumUsers.find(({ role }) => role === AlbumUserRole.Owner)!;
      const sharedLink = SharedLinkFactory.from({ userId: owner.id, albumId: album.id }).album(album).build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.remove.mockResolvedValue();
      mocks.album.getUserIds.mockResolvedValue([owner.id, editor.id]);

      await sut.remove(AuthFactory.create(owner), sharedLink.id);

      expectResourceEvents(
        mocks,
        {
          userIds: [owner.id, editor.id],
          changed: [Resource.album(album), Resource.albumStatistics()],
        },
        { userIds: [owner.id], deleted: [Resource.sharedLink(sharedLink)] },
      );
    });
  });

  describe('addAssets', () => {
    it('should not work on album shared links', async () => {
      const sharedLink = SharedLinkFactory.from().album().build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));

      await expect(sut.addAssets(authStub.admin, 'link-1', { assetIds: ['asset-1'] })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should add assets to a shared link', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from()
        .asset(asset, (builder) => builder.exif())
        .build();
      const newAsset = AssetFactory.create();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([newAsset.id]));

      await expect(
        sut.addAssets(authStub.admin, sharedLink.id, { assetIds: [asset.id, 'asset-2', newAsset.id] }),
      ).resolves.toEqual([
        { assetId: asset.id, success: false, error: AssetIdErrorReason.DUPLICATE },
        { assetId: 'asset-2', success: false, error: AssetIdErrorReason.NO_PERMISSION },
        { assetId: newAsset.id, success: true },
      ]);

      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledTimes(1);
      expect(mocks.sharedLink.update).toHaveBeenCalled();
      expect(mocks.sharedLink.update).toHaveBeenCalledWith({
        ...getForSharedLink(sharedLink),
        slug: null,
        assetIds: [newAsset.id],
      });
    });

    it('should handle all assets being duplicates', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from().asset(asset).build();
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);
      mocks.sharedLink.update.mockResolvedValue(sharedLink as any);

      const result = await sut.addAssets(authStub.admin, sharedLink.id, { assetIds: [asset.id] });

      expect(result).toEqual([{ assetId: asset.id, success: false, error: AssetIdErrorReason.DUPLICATE }]);
      expect(mocks.sharedLink.update).toHaveBeenCalled();
    });

    it('should tell only the link owner', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ ownerId: auth.user.id });
      const sharedLink = SharedLinkFactory.create({ userId: auth.user.id });
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));

      await sut.addAssets(auth, sharedLink.id, { assetIds: [asset.id] });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.sharedLink(sharedLink)] });
    });

    it('should not tell anyone when no asset was added', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from()
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await sut.addAssets(authStub.admin, sharedLink.id, { assetIds: [asset.id, 'asset-2'] });

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('removeAssets', () => {
    it('should not work on album shared links', async () => {
      const sharedLink = SharedLinkFactory.from().album().build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));

      await expect(sut.removeAssets(authStub.admin, sharedLink.id, { assetIds: ['asset-1'] })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should remove assets from a shared link', async () => {
      const asset = AssetFactory.create();
      const sharedLink = SharedLinkFactory.from()
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.create.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLinkAsset.remove.mockResolvedValue([asset.id]);

      await expect(
        sut.removeAssets(authStub.admin, sharedLink.id, { assetIds: [asset.id, 'asset-2'] }),
      ).resolves.toEqual([
        { assetId: asset.id, success: true },
        { assetId: 'asset-2', success: false, error: AssetIdErrorReason.NOT_FOUND },
      ]);

      expect(mocks.sharedLinkAsset.remove).toHaveBeenCalledWith(sharedLink.id, [asset.id, 'asset-2']);
      expect(mocks.sharedLink.update).toHaveBeenCalledWith(expect.objectContaining({ assets: [] }));
    });

    it('should handle all assets not found', async () => {
      const sharedLink = SharedLinkFactory.from().build();
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);
      mocks.sharedLinkAsset.remove.mockResolvedValue([]);
      mocks.sharedLink.update.mockResolvedValue(sharedLink as any);

      const result = await sut.removeAssets(authStub.admin, sharedLink.id, { assetIds: ['missing-1', 'missing-2'] });

      expect(result).toEqual([
        { assetId: 'missing-1', success: false, error: AssetIdErrorReason.NOT_FOUND },
        { assetId: 'missing-2', success: false, error: AssetIdErrorReason.NOT_FOUND },
      ]);
    });

    it('should tell only the link owner', async () => {
      const auth = AuthFactory.create();
      const asset = AssetFactory.create({ ownerId: auth.user.id });
      const sharedLink = SharedLinkFactory.from({ userId: auth.user.id })
        .asset(asset, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLinkAsset.remove.mockResolvedValue([asset.id]);

      await sut.removeAssets(auth, sharedLink.id, { assetIds: [asset.id] });

      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.sharedLink(sharedLink)] });
    });

    it('should not tell anyone when no asset was removed', async () => {
      const sharedLink = SharedLinkFactory.from()
        .asset({}, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLink.update.mockResolvedValue(getForSharedLink(sharedLink));
      mocks.sharedLinkAsset.remove.mockResolvedValue([]);

      await sut.removeAssets(authStub.admin, sharedLink.id, { assetIds: ['asset-2'] });

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('getMetadataTags', () => {
    beforeEach(() => {
      mocks.album.getMetadataForIds.mockResolvedValue([]);
    });

    it('should return null when auth is not a shared link', async () => {
      await expect(sut.getMetadataTags(authStub.admin)).resolves.toBe(null);

      expect(mocks.sharedLink.get).not.toHaveBeenCalled();
    });

    it('should return null when shared link has a password', async () => {
      const auth = factory.auth({ user: {}, sharedLink: { password: 'password' } });

      await expect(sut.getMetadataTags(auth)).resolves.toBe(null);

      expect(mocks.sharedLink.get).not.toHaveBeenCalled();
    });

    it('should return metadata tags', async () => {
      const sharedLink = SharedLinkFactory.from({ description: null })
        .asset({}, (builder) => builder.exif())
        .build();
      mocks.sharedLink.get.mockResolvedValue(getForSharedLink(sharedLink));

      await expect(sut.getMetadataTags(authStub.adminSharedLink)).resolves.toEqual({
        description: '1 shared photos & videos',
        imageUrl: `https://my.immich.app/api/assets/${sharedLink.assets[0].id}/thumbnail?key=${sharedLink.key.toString('base64url')}`,
        title: 'Public Share',
      });

      expect(mocks.sharedLink.get).toHaveBeenCalled();
    });

    it('should return metadata tags with a default image path if the asset id is not set', async () => {
      mocks.sharedLink.get.mockResolvedValue({ ...sharedLinkStub.individual, album: null, assets: [] });
      await expect(sut.getMetadataTags(authStub.adminSharedLink)).resolves.toEqual({
        description: '0 shared photos & videos',
        imageUrl: `https://my.immich.app/feature-panel.png`,
        title: 'Public Share',
      });

      expect(mocks.sharedLink.get).toHaveBeenCalled();
    });

    it('should return album name as title when shared link has an album', async () => {
      const album = AlbumFactory.from({ albumName: 'Vacation Photos' }).build();
      const sharedLink = {
        ...sharedLinkStub.individual,
        album: { ...album, albumThumbnailAssetId: null },
        assets: [],
      };
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);

      const result = await sut.getMetadataTags(authStub.adminSharedLink);

      expect(result).toMatchObject({ title: 'Vacation Photos' });
    });

    it('should use album thumbnail asset for image URL when available', async () => {
      const thumbnailAssetId = newUuid();
      const album = AlbumFactory.from({ albumName: 'Test Album' }).build();
      const sharedLink = {
        ...sharedLinkStub.individual,
        album: { ...album, albumThumbnailAssetId: thumbnailAssetId, assets: [] },
        assets: [],
      };
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);

      const result = await sut.getMetadataTags(authStub.adminSharedLink);

      expect(result?.imageUrl).toContain(`/api/assets/${thumbnailAssetId}/thumbnail`);
    });

    it('should use shared link description when available', async () => {
      const sharedLink = {
        ...sharedLinkStub.individual,
        description: 'My custom description',
        album: null,
        assets: [],
      };
      mocks.sharedLink.get.mockResolvedValue(sharedLink);

      const result = await sut.getMetadataTags(authStub.adminSharedLink);

      expect(result).toMatchObject({ description: 'My custom description' });
    });

    it('should use the album asset count when shared link has an album', async () => {
      const album = AlbumFactory.from({ albumName: 'Test Album' }).build();
      const sharedLink = {
        ...sharedLinkStub.individual,
        album: { ...album, albumThumbnailAssetId: null },
        assets: [],
      };
      mocks.sharedLink.get.mockResolvedValue(sharedLink as any);
      mocks.album.getMetadataForIds.mockResolvedValue([
        { albumId: album.id, assetCount: 3, startDate: null, endDate: null, lastModifiedAssetTimestamp: null },
      ]);

      const result = await sut.getMetadataTags(authStub.adminSharedLink);

      expect(result).toMatchObject({ description: '3 shared photos & videos' });
      // A link with no space counts the album's own rows only (#1018).
      expect(mocks.album.getMetadataForIds).toHaveBeenCalledWith([album.id], {});
    });

    it('should use defaultDomain when provided', async () => {
      mocks.sharedLink.get.mockResolvedValue({ ...sharedLinkStub.individual, album: null, assets: [] });

      const result = await sut.getMetadataTags(authStub.adminSharedLink, 'https://custom.domain.com');

      expect(result?.imageUrl).toContain('custom.domain.com');
    });
  });
});
