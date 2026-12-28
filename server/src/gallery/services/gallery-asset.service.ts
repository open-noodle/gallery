import { BadRequestException, Injectable, NotFoundException, ServiceUnavailableException } from '@nestjs/common';
import { isAbsolute } from 'node:path';
import { Readable } from 'node:stream';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetEditableDto, AssetEditableResponseDto, AssetFavoriteUpdateDto } from 'src/dtos/asset.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetType, CacheControl, JobName, Permission } from 'src/enum.js';
import { AssetSpacesDto, AssetSpacesResponseDto } from 'src/gallery/dtos/asset-spaces.dto.js';
import {
  AssetImageAdjustDto,
  AssetImageAdjustResponseDto,
  NEUTRAL_IMAGE_ADJUST,
  hasPortrait,
  isNeutralImageAdjust,
  mergeImageAdjust,
} from 'src/gallery/dtos/image-adjust.dto.js';
import {
  MAX_PICTURES,
  type AssetMarkupDto,
  type AssetMarkupFacesResponseDto,
  type AssetMarkupResponseDto,
  type MarkupMark,
  type MarkupPictures,
} from 'src/gallery/dtos/markup.dto.js';
import { AssetVideoTrimDto, AssetVideoTrimResponseDto } from 'src/gallery/dtos/video-trim.dto.js';
import { checkAssetEditAccess } from 'src/gallery/utils/access-grants.js';
import { logCrossOwnerEdit } from 'src/gallery/utils/cross-owner-edit.js';
import { requireEditableImage } from 'src/gallery/utils/editable-image.js';
import { findEyes } from 'src/gallery/utils/lens-faces.js';
import { pictureIdsOf, readMarkup } from 'src/gallery/utils/markup.js';
import { isSpatialSceneEnabled } from 'src/gallery/utils/spatial-scene.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';
import { requireAccess } from 'src/utils/access.js';
import { ImmichStreamResponse, type ImmichMediaResponse } from 'src/utils/file.js';
import { isFacialRecognitionEnabled } from 'src/utils/misc.js';

/**
#763 canonical write surface for per-user favorites (PUT /assets/favorites), also called by
the deprecated `isFavorite` alias on AssetService `update`/`updateAll` (§8.1) — the alias keeps its own,
STRICTER Permission.AssetUpdate route guard, so it can only ever be narrower than this function,
never wider. See specs/2026-07-20-per-user-favorites-design.md §5.1.
*/
export const updateAssetFavorites = async (
  accessRepository: AccessRepository,
  assetFavoriteRepository: AssetFavoriteRepository,
  auth: AuthDto,
  dto: AssetFavoriteUpdateDto,
): Promise<void> => {
  // §5.1: a shared-link session's `auth.user` is the LINK OWNER's identity, not an authenticated
  // caller (AuthDto.user is non-optional; sharedLink is the optional field that marks this case —
  // see auth.dto.ts:16,18). Without this explicit guard, an anonymous visitor holding a share link
  // would create asset_favorite rows attributed to the owner: an unauthenticated write in a real
  // user's name. No route on this DTO declares `sharedLink: true`, but this guard is deliberately
  // NOT relied on that route metadata alone — it must hold even if that ever changes.
  if (auth.sharedLink) {
    throw new BadRequestException('Shared link sessions cannot set favorites');
  }

  // The subject is ALWAYS the caller (E4/E7): nothing in AssetFavoriteUpdateDto can name another
  // user, and elevated session permission (auth.session.hasElevatedPermission) never widens this —
  // it only ever grants the CALLER extra read access (e.g. their own Locked assets), never lets
  // them write on someone else's behalf.
  await requireAccess(accessRepository, { auth, permission: Permission.AssetRead, ids: dto.ids });

  await (dto.isFavorite
    ? assetFavoriteRepository.addAll(auth.user.id, dto.ids)
    : assetFavoriteRepository.removeAll(auth.user.id, dto.ids));
};

// Fork asset endpoints served by GalleryAssetController: per-user favorites, the editable-subset and spaces-of-assets
// queries, video trim and image colour adjustment.
@Injectable()
export class GalleryAssetService extends BaseService {
  async getEditable(auth: AuthDto, dto: AssetEditableDto): Promise<AssetEditableResponseDto> {
    // Deliberately a bare access check, not a second implementation of the rule: this IS
    // the same call the write will make, so the answer cannot drift from enforcement.
    const editable = await checkAssetEditAccess(this.accessRepository, { auth, ids: dto.assetIds });
    return { editableAssetIds: [...editable] };
  }

  async getSpaces(auth: AuthDto, dto: AssetSpacesDto): Promise<AssetSpacesResponseDto> {
    // The link's owner is not the visitor: never list their spaces, whatever the route metadata says.
    if (auth.sharedLink) {
      return { assets: [] };
    }
    // Most thumbnails are in no space: find the hits first, so the access check only runs on them.
    const rows = await this.sharedSpaceRepository.getMemberSpaceIdsByAssetIds(auth.user.id, dto.assetIds);
    const readable = await this.checkAccess({
      auth,
      permission: Permission.AssetRead,
      ids: rows.map(({ assetId }) => assetId),
    });
    const spaceIds = new Map<string, string[]>();
    for (const { assetId, spaceId } of rows) {
      if (readable.has(assetId)) {
        spaceIds.set(assetId, [...(spaceIds.get(assetId) ?? []), spaceId]);
      }
    }
    return { assets: [...spaceIds].map(([assetId, ids]) => ({ assetId, spaceIds: ids })) };
  }

  async updateFavorites(auth: AuthDto, dto: AssetFavoriteUpdateDto): Promise<void> {
    await updateAssetFavorites(this.accessRepository, this.assetFavoriteRepository, auth, dto);
    // Favorites are per user, so only the caller's own tabs change (upstream sends the same from updateAssets).
    this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.assets(), Resource.mapMarkers()] });
  }

  async getTrim(auth: AuthDto, id: string): Promise<AssetVideoTrimResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [id] });

    const asset = await this.videoTrimRepository.getForTrim(id);
    if (!asset || asset.startTime === null || asset.endTime === null) {
      throw new NotFoundException('Asset is not trimmed');
    }

    return { startTime: asset.startTime, endTime: asset.endTime, originalDuration: (asset.duration ?? 0) / 1000 };
  }

  async setTrim(auth: AuthDto, id: string, dto: AssetVideoTrimDto): Promise<AssetVideoTrimResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });

    const asset = await this.videoTrimRepository.getForTrim(id);
    if (!asset) {
      throw new BadRequestException('Asset not found');
    }

    if (asset.type !== AssetType.Video) {
      throw new BadRequestException('Trim is only supported for video assets');
    }

    if (asset.livePhotoVideoId) {
      throw new BadRequestException('Trimming live photos is not supported');
    }

    // External-library originals are absolute paths outside the media location; S3 originals are relative keys.
    if (isAbsolute(asset.originalPath) && !StorageCore.isImmichPath(asset.originalPath)) {
      throw new BadRequestException('Video trimming is not available for external library videos');
    }

    const durationSeconds = (asset.duration ?? 0) / 1000;
    if (durationSeconds <= 0) {
      throw new BadRequestException('Video duration is not available');
    }

    if (durationSeconds < 2) {
      throw new BadRequestException('Video is too short to trim (minimum 2 seconds)');
    }

    if (dto.endTime > durationSeconds) {
      throw new BadRequestException('End time exceeds video duration');
    }

    if (dto.startTime === 0 && dto.endTime >= durationSeconds) {
      if (asset.startTime === null) {
        throw new BadRequestException('Trim must actually remove content');
      }
      // Web sends the full range when the handles are dragged back out: that is an undo, not a full-length re-encode.
      await this.removeTrim(auth, id);
      return { startTime: 0, endTime: durationSeconds, originalDuration: durationSeconds };
    }

    // getProbeInput hands ffprobe a path (disk) or a presigned URL (S3), so the request never downloads the video.
    let probeResult: Awaited<ReturnType<typeof this.mediaRepository.probe>>;
    try {
      probeResult = await this.mediaRepository.probe(await this.backendMedia.getProbeInput(asset.originalPath));
    } catch {
      // ffprobe echoes its input in stderr, and for S3 that is a presigned URL (a credential): log the id only.
      this.logger.error(`Failed to probe video for trim (asset ${id})`);
      throw new BadRequestException('Unable to read video for trimming');
    }
    if (probeResult.videoStreams.length === 0) {
      throw new BadRequestException('Cannot trim audio-only files');
    }

    await this.videoTrimRepository.upsert(id, dto.startTime, dto.endTime);
    // The trimmed thumbnails are the asset's edited ones, which clients request while isEdited is set.
    await this.assetRepository.update({ id, isEdited: true });
    await this.jobRepository.queue({
      name: JobName.AssetVideoTrimGenerate,
      data: await this.assetEditJobData(auth, id),
    });
    await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);

    return { startTime: dto.startTime, endTime: dto.endTime, originalDuration: durationSeconds };
  }

  async removeTrim(auth: AuthDto, id: string): Promise<void> {
    await this.requireAccess({ auth, permission: Permission.AssetEditDelete, ids: [id] });

    if (await this.videoTrimRepository.delete(id)) {
      await this.assetRepository.update({ id, isEdited: false });
      await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);
    }
    // The trim job removes the trimmed files and regenerates thumbnails; clients wait for its AssetEditReadyV2.
    await this.jobRepository.queue({
      name: JobName.AssetVideoTrimGenerate,
      data: await this.assetEditJobData(auth, id),
    });
  }

  async getAdjust(auth: AuthDto, id: string): Promise<AssetImageAdjustResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [id] });
    return (await this.imageAdjustRepository.get(id)) ?? { ...NEUTRAL_IMAGE_ADJUST };
  }

  async setAdjust(auth: AuthDto, id: string, dto: AssetImageAdjustDto): Promise<AssetImageAdjustResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });

    const adjust = mergeImageAdjust(await this.imageAdjustRepository.get(id), dto);

    // Web sends all-neutral values when the sliders are back at zero: that removes the adjustment.
    if (isNeutralImageAdjust(adjust)) {
      await this.removeAdjust(auth, id);
      return { ...NEUTRAL_IMAGE_ADJUST };
    }

    await this.requireAdjustable(id);
    // The editor asks for the map before it can blur anything, so only another client gets here without one.
    if (hasPortrait(adjust) && !(await this.imageAdjustRepository.getDepthMap(id))) {
      throw new BadRequestException('A portrait blur or light needs the depth map of the photo');
    }

    await this.imageAdjustRepository.upsert(id, adjust);
    await this.jobRepository.queue({
      name: JobName.AssetEditThumbnailGeneration,
      data: await this.assetEditJobData(auth, id),
    });
    await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);

    return adjust;
  }

  /**
  The depth map the Portrait tools draw by, of the photo as it was taken. Made when an editor first asks for it: a job
  could wait behind a whole library's Spatial Scene maps while someone looks at a spinner.
  */
  async getAdjustDepth(auth: AuthDto, id: string): Promise<ImmichMediaResponse> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });

    // Kept maps stay usable while Spatial Scene is off, so a saved blur can still be changed.
    const depth = (await this.imageAdjustRepository.getDepthMap(id)) ?? (await this.createAdjustDepth(id));
    // Not from storage, which may answer with a redirect to S3: the editor reads the pixels.
    return new ImmichStreamResponse({
      stream: Readable.from(depth),
      length: depth.length,
      contentType: 'image/png',
      cacheControl: CacheControl.PrivateWithoutCache,
    });
  }

  private async createAdjustDepth(id: string): Promise<Buffer> {
    const { machineLearning } = await this.getConfig({ withCache: true });
    if (!isSpatialSceneEnabled(machineLearning)) {
      throw new BadRequestException('Spatial Scene is disabled');
    }
    await this.requireAdjustable(id);
    const preview = await this.imageAdjustRepository.getOriginalPreview(id);
    if (!preview) {
      throw new NotFoundException('Asset has no preview');
    }

    const { modelName } = machineLearning.spatialScene;
    try {
      const { depth } = await this.galleryMachineLearningRepository.estimateDepth(preview, { modelName });
      const map = Buffer.from(depth, 'base64');
      await this.imageAdjustRepository.addDepthMap(id, map);
      return map;
    } catch (error) {
      this.logger.error(`Could not make a depth map of asset ${id}: ${error instanceof Error ? error.message : error}`);
      throw new ServiceUnavailableException('Could not make a depth map');
    }
  }

  /** The same images Immich lets you edit (AssetService.editAsset): the adjusted thumbnails are its edited ones. */
  private async requireAdjustable(id: string) {
    const asset = await this.assetRepository.getForEdit(id);
    requireEditableImage(asset);
  }

  async getMarkup(auth: AuthDto, id: string): Promise<AssetMarkupResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [id] });
    const { marks, pictures } = await this.imageAdjustRepository.getMarks(id);
    return this.mapMarkup(marks, pictures);
  }

  async setMarkup(auth: AuthDto, id: string, dto: AssetMarkupDto): Promise<AssetMarkupResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });

    const markup = readMarkup(dto);
    if (!markup) {
      await this.removeMarkup(auth, id);
      return { marks: [] };
    }

    await this.requireAdjustable(id);
    const pictures = await this.getPictures(auth, id, markup.marks);
    await this.imageAdjustRepository.upsertMarkup(id, markup, pictures);
    await this.jobRepository.queue({
      name: JobName.AssetEditThumbnailGeneration,
      data: await this.assetEditJobData(auth, id),
    });
    await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);

    return this.mapMarkup(markup.marks, pictures);
  }

  private mapMarkup(marks: MarkupMark[], pictures: MarkupPictures): AssetMarkupResponseDto {
    const entries = Object.entries(pictures);
    return { marks, ...(entries.length > 0 && { pictures: entries.map(([id, data]) => ({ id, data })) }) };
  }

  /**
  The stickers in the marks. The photo keeps its own copy: whoever may edit it can draw it again, also after the sticker
  was deleted, and nobody else's stickers can be read by putting their id on a photo.
  */
  private async getPictures(auth: AuthDto, id: string, marks: MarkupMark[]): Promise<MarkupPictures> {
    const ids = pictureIdsOf(marks);
    if (ids.length === 0) {
      return {};
    }
    if (ids.length > MAX_PICTURES) {
      throw new BadRequestException(`A photo can have at most ${MAX_PICTURES} different stickers of your own`);
    }
    const { pictures: kept } = await this.imageAdjustRepository.getMarks(id);
    const missing = ids.filter((id) => !kept[id]);
    const own = missing.length > 0 ? await this.imageAdjustRepository.getStickerPictures(auth.user.id, missing) : [];
    if (own.length !== missing.length) {
      throw new BadRequestException('Sticker not found');
    }
    const added = Object.fromEntries(own.map(({ id, picture }) => [id, picture.toString('base64')]));
    return Object.fromEntries(ids.map((id) => [id, kept[id] ?? added[id]]));
  }

  /**
  Where the eyes are in the photo as it was taken, for a lens to sit on. Looked for each time an editor asks and not
  kept. Finds nothing while facial recognition is off: the editor then lets people show it the eyes.
  */
  async getMarkupFaces(auth: AuthDto, id: string): Promise<AssetMarkupFacesResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });

    const { machineLearning } = await this.getConfig({ withCache: true });
    if (!isFacialRecognitionEnabled(machineLearning)) {
      return { faces: [] };
    }
    await this.requireAdjustable(id);
    const preview = await this.imageAdjustRepository.getOriginalPreview(id);
    if (!preview) {
      return { faces: [] };
    }
    try {
      return {
        faces: findEyes(await this.machineLearningRepository.detectFaces(preview, machineLearning.facialRecognition)),
      };
    } catch (error) {
      this.logger.warn(`Could not find the eyes in asset ${id}: ${error instanceof Error ? error.message : error}`);
      throw new ServiceUnavailableException('Could not look for faces');
    }
  }

  async removeMarkup(auth: AuthDto, id: string): Promise<void> {
    await this.requireAccess({ auth, permission: Permission.AssetEditDelete, ids: [id] });

    if (await this.imageAdjustRepository.deleteMarkup(id)) {
      await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);
    }
    // As in `removeAdjust`: clients wait for the edit job.
    await this.jobRepository.queue({
      name: JobName.AssetEditThumbnailGeneration,
      data: await this.assetEditJobData(auth, id),
    });
  }

  async removeAdjust(auth: AuthDto, id: string): Promise<void> {
    await this.requireAccess({ auth, permission: Permission.AssetEditDelete, ids: [id] });

    if (await this.imageAdjustRepository.delete(id)) {
      await logCrossOwnerEdit(this.accessRepository, this.sharedSpaceRepository, this.logger, auth, [id]);
    }
    // The edit job removes or regenerates the edited files; clients wait for its AssetEditReadyV2.
    await this.jobRepository.queue({
      name: JobName.AssetEditThumbnailGeneration,
      data: await this.assetEditJobData(auth, id),
    });
  }
}
