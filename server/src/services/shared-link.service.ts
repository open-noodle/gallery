import { BadRequestException, ForbiddenException, Injectable, UnauthorizedException } from '@nestjs/common';
import { PostgresError } from 'postgres';
import { SharedLink } from 'src/database.js';
import { AssetIdErrorReason, AssetIdsResponseDto } from 'src/dtos/asset-ids.response.dto.js';
import { AssetIdsDto } from 'src/dtos/asset.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import {
  SharedLinkCreateDto,
  SharedLinkEditDto,
  SharedLinkLoginDto,
  SharedLinkResponseDto,
  SharedLinkSearchDto,
  mapSharedLink,
} from 'src/dtos/shared-link.dto.js';
import { Permission, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import { withoutPrivateDenied, withoutPrivateHidden } from 'src/gallery/utils/access-private.js';
import { AlbumMetadataScope, sharedLinkAlbumMetadataScope } from 'src/gallery/utils/album-metadata-scope.js';
import {
  linkAssetIdsSeenBy,
  mapSharedLinksWithCovers,
  withAlbumCovers,
  withSharedLinkAlbumCovers,
  withoutPrivateLinkAssets,
} from 'src/gallery/utils/album-private.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';
import { asDateTimeString } from 'src/utils/date.js';
import { OpenGraphTags, findOrFail, getExternalDomain } from 'src/utils/misc.js';
import { sharedLinkPublisherRoles } from 'src/utils/shared-link-space-tether.js';

@Injectable()
export class SharedLinkService extends BaseService {
  async getAll(auth: AuthDto, { id, albumId }: SharedLinkSearchDto): Promise<SharedLinkResponseDto[]> {
    return this.sharedLinkRepository
      .getAll({ userId: auth.user.id, id, albumId })

      .then((links) => mapSharedLinksWithCovers(this.spaceAlbumRepository, auth, links));
  }

  async login(auth: AuthDto, dto: SharedLinkLoginDto) {
    if (!auth.sharedLink) {
      throw new ForbiddenException();
    }

    const sharedLink = await this.findOrFail(auth.user.id, auth.sharedLink.id);
    const { id, password } = sharedLink;

    if (!password) {
      throw new BadRequestException('Shared link is not password protected');
    }

    if (password !== dto.password) {
      throw new UnauthorizedException('Invalid password');
    }

    return {
      // Anonymous visitor path — redact who owns what (#1018).
      sharedLink: await this.mapWithAlbumMetadata(
        sharedLink,
        { auth, redactAssetOwners: true },
        sharedLinkAlbumMetadataScope(auth.sharedLink),
      ),
      token: this.asToken({ id, password }),
    };
  }

  async getMine(auth: AuthDto, authTokens: string[]) {
    if (!auth.sharedLink) {
      throw new ForbiddenException();
    }

    const sharedLink = await this.findOrFail(auth.user.id, auth.sharedLink.id);
    const { id, password } = sharedLink;

    if (password && !authTokens.includes(this.asToken({ id, password }))) {
      throw new UnauthorizedException('Password required');
    }

    // Anonymous visitor path — redact who owns what (#1018).
    return this.mapWithAlbumMetadata(
      sharedLink,
      { auth, redactAssetOwners: true },
      sharedLinkAlbumMetadataScope(auth.sharedLink),
    );
  }

  async get(auth: AuthDto, id: string): Promise<SharedLinkResponseDto> {
    const sharedLink = await this.findOrFail(auth.user.id, id);
    const spaceId = await this.spaceAlbumRepository.getSharedLinkSpaceId(id);
    return this.mapWithAlbumMetadata(
      sharedLink,
      { auth },
      sharedLinkAlbumMetadataScope({ userId: sharedLink.userId, spaceId }),
    );
  }

  async create(auth: AuthDto, dto: SharedLinkCreateDto): Promise<SharedLinkResponseDto> {
    // #1018: a link created from inside a space is authorized against the SPACE, not against
    // asset ownership, so it can cover what the space shows rather than only the creator's own
    // photos. Both branches below require the caller to be an Owner/Editor of the space first —
    // the same role that may already act on assets it does not own (#764 contributions).
    if (dto.spaceId) {
      await this.requireSpaceEditor(auth, dto.spaceId);
    }

    switch (dto.type) {
      case SharedLinkType.Album: {
        if (!dto.albumId) {
          throw new BadRequestException('Invalid albumId');
        }

        if (dto.spaceId) {
          // The album must be live-linked to this very space, and the caller must still be a
          // member of it. An album linked to some OTHER space grants nothing here.
          const spaceIds = await this.sharedSpaceRepository.getMemberSpaceIdsLinkingAlbum(dto.albumId, auth.user.id);
          if (!spaceIds.includes(dto.spaceId)) {
            throw new BadRequestException('Album is not linked to this space');
          }
        } else {
          await this.requireAccess({ auth, permission: Permission.AlbumShare, ids: [dto.albumId] });
        }
        break;
      }

      case SharedLinkType.Individual: {
        if (!dto.assetIds || dto.assetIds.length === 0) {
          throw new BadRequestException('Invalid assetIds');
        }

        if (dto.spaceId) {
          // Every asset must be visible in the space through one of its four paths (direct add,
          // linked library, linked album, cross-owner contribution). Deliberately NOT unioned
          // with `AssetShare`: a link that claims to come from a space must contain only that
          // space's assets, or the tether on the read side would have nothing to re-derive.
          const allowed = await withoutPrivateDenied(
            this.accessRepository,
            auth,
            new Set(dto.assetIds),
            await this.accessRepository.spaceAsset.checkSpaceAccessForSpace(
              auth.user.id,
              dto.spaceId,
              new Set(dto.assetIds),
            ),
          );
          const denied = dto.assetIds.filter((assetId) => !allowed.has(assetId));
          if (denied.length > 0) {
            throw new BadRequestException('Not found or not visible in this space');
          }
        } else {
          await this.requireAccess({ auth, permission: Permission.AssetShare, ids: dto.assetIds });
        }

        break;
      }
    }

    try {
      const sharedLink = await this.sharedLinkRepository.create({
        key: this.cryptoRepository.randomBytes(50),
        userId: auth.user.id,
        type: dto.type,
        albumId: dto.albumId || null,
        assetIds: dto.assetIds,
        description: dto.description || null,
        password: dto.password,
        expiresAt: dto.expiresAt || null,
        allowUpload: dto.allowUpload ?? false,
        allowDownload: dto.showMetadata !== false && (dto.allowDownload ?? true),
        showExif: dto.showMetadata ?? true,
        slug: dto.slug || null,
        spaceId: dto.spaceId || null,
      });
      this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.sharedLinks()] });
      if (sharedLink.albumId) {
        const userIds = await this.albumRepository.getUserIds(sharedLink.albumId);
        this.resourceRepository.send({
          userIds,
          changed: [Resource.album({ id: sharedLink.albumId }), Resource.albumStatistics()],
        });
      }

      return mapSharedLink(await withoutPrivateLinkAssets(this.accessRepository, sharedLink), { auth });
    } catch (error) {
      this.handleError(error);
    }
  }

  /**
  #1018: only a space Owner/Editor may publish a link that reaches other members' photos.
  Rejects BEFORE any asset or album lookup, so a Viewer never learns what a space contains
  from the shape of the error.
  */
  private async requireSpaceEditor(auth: AuthDto, spaceId: string): Promise<void> {
    const member = await this.sharedSpaceRepository.getMember(spaceId, auth.user.id);
    if (!member || !sharedLinkPublisherRoles.includes(member.role as SharedSpaceRole)) {
      throw new BadRequestException('Not found or no shared space editor access');
    }
  }

  private handleError(error: unknown): never {
    if ((error as PostgresError).constraint_name === 'shared_link_slug_uq') {
      this.logger.debug('Shared link with this slug already exists');
      throw new BadRequestException('Failed to save shared link');
    }
    throw error;
  }

  async update(auth: AuthDto, id: string, dto: SharedLinkEditDto) {
    await this.findOrFail(auth.user.id, id);
    try {
      const sharedLink = await this.sharedLinkRepository.update({
        id,
        userId: auth.user.id,
        description: dto.description,
        password: dto.password,
        expiresAt: dto.expiresAt,
        allowUpload: dto.allowUpload,
        allowDownload: dto.allowDownload,
        showExif: dto.showMetadata,
        slug: dto.slug || null,
      });
      this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.sharedLink({ id })] });
      return mapSharedLink(await withoutPrivateLinkAssets(this.accessRepository, sharedLink), { auth });
    } catch (error) {
      this.handleError(error);
    }
  }

  async remove(auth: AuthDto, id: string): Promise<void> {
    const sharedLink = await this.findOrFail(auth.user.id, id);
    await this.sharedLinkRepository.remove(sharedLink.id);
    this.resourceRepository.send({ userIds: [auth.user.id], deleted: [Resource.sharedLink({ id })] });
    if (!sharedLink.albumId) {
      return;
    }

    const userIds = await this.albumRepository.getUserIds(sharedLink.albumId);
    this.resourceRepository.send({
      userIds,
      changed: [Resource.album({ id: sharedLink.albumId }), Resource.albumStatistics()],
    });
  }

  // TODO: replace `userId` with permissions and access control checks
  private findOrFail(userId: string, id: string) {
    return findOrFail(() => this.sharedLinkRepository.get(userId, id), 'Shared link');
  }

  async addAssets(auth: AuthDto, id: string, dto: AssetIdsDto): Promise<AssetIdsResponseDto[]> {
    const sharedLink = await this.findOrFail(auth.user.id, id);
    if (sharedLink.type !== SharedLinkType.Individual) {
      throw new BadRequestException('Invalid shared link type');
    }

    const existingAssetIds = await linkAssetIdsSeenBy(this.accessRepository, auth, sharedLink, dto.assetIds);
    const notPresentAssetIds = dto.assetIds.filter((assetId) => !existingAssetIds.has(assetId));
    const allowedAssetIds = await this.checkAccess({
      auth,
      permission: Permission.AssetShare,
      ids: notPresentAssetIds,
    });

    const results: AssetIdsResponseDto[] = [];
    for (const assetId of dto.assetIds) {
      const hasAsset = existingAssetIds.has(assetId);
      if (hasAsset) {
        results.push({ assetId, success: false, error: AssetIdErrorReason.DUPLICATE });
        continue;
      }

      const hasAccess = allowedAssetIds.has(assetId);
      if (!hasAccess) {
        results.push({ assetId, success: false, error: AssetIdErrorReason.NO_PERMISSION });
        continue;
      }

      results.push({ assetId, success: true });
    }

    const addedAssetIds = results.filter(({ success }) => success).map(({ assetId }) => assetId);
    await this.sharedLinkRepository.update({ ...sharedLink, assetIds: addedAssetIds });
    if (addedAssetIds.length > 0) {
      this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.sharedLink({ id })] });
    }

    return results;
  }

  async removeAssets(auth: AuthDto, id: string, dto: AssetIdsDto): Promise<AssetIdsResponseDto[]> {
    const sharedLink = await this.findOrFail(auth.user.id, id);

    if (sharedLink.type !== SharedLinkType.Individual) {
      throw new BadRequestException('Invalid shared link type');
    }

    const visibleIds = await withoutPrivateHidden(this.accessRepository, auth, new Set(dto.assetIds));
    const removedAssetIds = await this.sharedLinkAssetRepository.remove(id, [...visibleIds]);

    const results: AssetIdsResponseDto[] = [];
    for (const assetId of dto.assetIds) {
      const wasRemoved = removedAssetIds.includes(assetId);
      if (!wasRemoved) {
        results.push({ assetId, success: false, error: AssetIdErrorReason.NOT_FOUND });
        continue;
      }

      results.push({ assetId, success: true });
      sharedLink.assets = sharedLink.assets.filter((asset) => asset.id !== assetId);
    }

    await this.sharedLinkRepository.update(sharedLink);
    if (removedAssetIds.length > 0) {
      this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.sharedLink({ id })] });
    }

    return results;
  }

  async getMetadataTags(auth: AuthDto, defaultDomain?: string): Promise<null | OpenGraphTags> {
    if (!auth.sharedLink || auth.sharedLink.password) {
      return null;
    }

    const config = await this.getConfig({ withCache: true });
    const sharedLink = await this.findOrFail(auth.sharedLink.userId, auth.sharedLink.id);
    const [album] = sharedLink.album ? await withAlbumCovers(this.spaceAlbumRepository, auth, [sharedLink.album]) : [];
    const assetId = album?.albumThumbnailAssetId || sharedLink.assets[0]?.id;
    const [albumMetadata] = sharedLink.album
      ? await this.albumRepository.getMetadataForIds(
          [sharedLink.album.id],
          sharedLinkAlbumMetadataScope(auth.sharedLink),
        )
      : [];
    const assetCount = sharedLink.assets.length > 0 ? sharedLink.assets.length : albumMetadata?.assetCount || 0;
    const imagePath = assetId
      ? `/api/assets/${assetId}/thumbnail?key=${sharedLink.key.toString('base64url')}`
      : '/feature-panel.png';

    return {
      title: sharedLink.album ? sharedLink.album.albumName : 'Public Share',
      description: sharedLink.description || `${assetCount} shared photos & videos`,
      imageUrl: new URL(imagePath, getExternalDomain(config.server, defaultDomain)).href,
    };
  }

  private async mapWithAlbumMetadata(
    sharedLink: SharedLink,
    options: Parameters<typeof mapSharedLink>[1],
    scope: AlbumMetadataScope,
  ) {
    const [response] = await withSharedLinkAlbumCovers(this.spaceAlbumRepository, options.auth, [
      mapSharedLink(sharedLink, options),
    ]);
    if (response.album) {
      const [metadata] = await this.albumRepository.getMetadataForIds([response.album.id], scope);
      response.album.startDate = asDateTimeString(metadata?.startDate ?? undefined);
      response.album.endDate = asDateTimeString(metadata?.endDate ?? undefined);
      response.album.assetCount = metadata?.assetCount ?? 0;
    }

    return response;
  }

  private asToken(sharedLink: { id: string; password: string }) {
    return this.cryptoRepository.hashSha256(`${sharedLink.id}-${sharedLink.password}`).toString('base64');
  }
}
