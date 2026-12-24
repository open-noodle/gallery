import { BadRequestException, Injectable } from '@nestjs/common';
import { randomUUID } from 'node:crypto';
import { StorageCore } from 'src/cores/storage.core.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { AssetEditActionItem } from 'src/dtos/editing.dto.js';
import { AssetVisibility, ImageFormat, Permission, StorageFolder } from 'src/enum.js';
import type { AssetEditCopyDto, AssetEditCopyResponseDto } from 'src/gallery/dtos/edit-copy.dto.js';
import { NEUTRAL_IMAGE_ADJUST, hasPortrait, mergeImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import { getCopyTags } from 'src/gallery/utils/copy-tags.js';
import { requireCropInBounds, requireEditableImage } from 'src/gallery/utils/editable-image.js';
import type { RenderedAdjust } from 'src/gallery/utils/image-adjust.js';
import { readMarkup } from 'src/gallery/utils/markup.js';
import { straightenBitmap } from 'src/gallery/utils/straighten.js';
import { Resource } from 'src/resource-paths.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { BaseService } from 'src/services/base.service.js';
import { MediaService } from 'src/services/media.service.js';
import type { UploadFile } from 'src/types.js';
import { getDimensions } from 'src/utils/asset.util.js';
import { getFileNameWithoutExtension } from 'src/utils/file.js';

// The copy is a photo of its own that may be edited again, so it is not compressed as hard as a preview may be.
const MIN_QUALITY = 92;

type Original = NonNullable<Awaited<ReturnType<EditCopyService['getOriginal']>>>;
type Copy = Awaited<ReturnType<EditCopyService['getCopy']>>;

/**
"Save a copy" in the photo editor: the photo with the edits on screen as a new photo, while the original and its own
edits stay as they are. See specs/2026-12-24-save-a-copy-design.md. It extends MediaService for its protected decoding
step; like VideoTrimService it registers none of MediaService's handlers a second time.
*/
@Injectable()
export class EditCopyService extends MediaService {
  async create(auth: AuthDto, id: string, dto: AssetEditCopyDto): Promise<AssetEditCopyResponseDto> {
    await this.requireAccess({ auth, permission: Permission.AssetEditCreate, ids: [id] });
    // uploadAsset asks this again, but only once the picture has been drawn.
    await this.requireAccess({ auth, permission: Permission.AssetUpload, ids: [auth.user.id] });

    const original = await this.getOriginal(id);
    requireEditableImage(await this.assetRepository.getForEdit(id));
    if (!original) {
      throw new BadRequestException('Asset not found');
    }

    const edits = (dto.edits ?? []) as AssetEditActionItem[];
    requireCropInBounds(edits, getDimensions(original.exifInfo));

    const markup = dto.markup && readMarkup(dto.markup);

    // As when saving, a value the client does not know keeps what is stored.
    const adjust = dto.adjust
      ? mergeImageAdjust(await this.imageAdjustRepository.get(id), dto.adjust)
      : { ...NEUTRAL_IMAGE_ADJUST };
    const depthMap = hasPortrait(adjust) ? await this.imageAdjustRepository.getDepthMap(id) : undefined;
    if (hasPortrait(adjust) && !depthMap) {
      throw new BadRequestException('A portrait blur or light needs the depth map of the photo');
    }

    const isOwner = original.ownerId === auth.user.id;
    const file = await this.render(auth, original, edits, { ...adjust, depthMap, markup });

    const visibility = isOwner ? original.visibility : AssetVisibility.Timeline;
    const copyId = await this.upload(auth, original, file, visibility);

    return { id: copyId, stackId: isOwner ? await this.stack(auth, original, copyId) : null };
  }

  private getOriginal(id: string) {
    return this.assetJobRepository.getForGenerateThumbnailJob(id);
  }

  private getCopy(id: string) {
    return this.assetRepository.getById(id);
  }

  private async render(
    auth: AuthDto,
    original: Original,
    edits: AssetEditActionItem[],
    adjust: RenderedAdjust,
  ): Promise<UploadFile> {
    const { image } = await this.getConfig({ withCache: true });
    await using source = await this.backendMedia.ensureLocalFile(original.originalPath);
    const decoded = await this.extractOriginalImage(original, image, true, source.localPath);
    using bitmap = await straightenBitmap(decoded.bitmap, adjust);

    // A JPEG has no transparency, so a sticker or a logo would get a background it never had.
    const format = bitmap.isTransparent ? ImageFormat.Webp : ImageFormat.Jpeg;
    const extension = format === ImageFormat.Webp ? '.webp' : '.jpg';
    const uuid = randomUUID();
    const folder = StorageCore.getNestedFolder(StorageFolder.Upload, auth.user.id, uuid);
    this.storageRepository.mkdirSync(folder);
    const path = `${folder}/${uuid}${extension}`;

    try {
      await this.mediaRepository.generateThumbnail(
        bitmap,
        {
          format,
          quality: Math.max(image.fullsize.quality, MIN_QUALITY),
          progressive: false,
          effort: image.fullsize.effort,
          decodingTier: 0,
          size: format === ImageFormat.Webp ? 16_383 : undefined,
          fit: 'inside',
          edits,
          adjust,
        },
        path,
      );

      const isOwner = original.ownerId === auth.user.id;
      const tags = getCopyTags(original.exifInfo, { isOwner });
      await this.metadataRepository.writeTags(path, tags);
      return await this.describe(uuid, path, `${this.getCopyName(original.originalFileName)}${extension}`);
    } catch (error) {
      await this.discard(path);
      throw error;
    }
  }

  private async describe(uuid: string, path: string, name: string): Promise<UploadFile> {
    const [checksum, { size }] = await Promise.all([
      this.cryptoRepository.hashFile(path),
      this.storageRepository.stat(path),
    ]);
    return { uuid, checksum, originalPath: path, originalName: name, size };
  }

  private getCopyName(originalFileName: string) {
    const name = getFileNameWithoutExtension(originalFileName);
    return name.endsWith('-edited') ? name : `${name}-edited`;
  }

  private async upload(auth: AuthDto, original: Original, file: UploadFile, visibility: AssetVisibility) {
    // The same edits draw the same file. After a lost answer that finds the copy already made; when that copy has been
    // edited, trashed or put away since, it is no longer what was asked for and this has to be another photo.
    const existingId = await this.assetRepository.getUploadAssetIdByChecksum(auth.user.id, file.checksum);
    if (existingId) {
      const existing = await this.getCopy(existingId);
      if (this.isAsMade(existing, visibility)) {
        await this.discard(file.originalPath);
        return existingId;
      }
      await this.metadataRepository.writeTags(file.originalPath, { ImageUniqueID: file.uuid.replaceAll('-', '') });
      file = await this.describe(file.uuid, file.originalPath, file.originalName);
    }

    const { fileCreatedAt, fileModifiedAt } = (await this.getCopy(original.id))!;
    const { id } = await BaseService.create(AssetMediaService, this).uploadAsset(
      auth,
      { fileCreatedAt, fileModifiedAt, visibility },
      file,
    );
    return id;
  }

  private isAsMade(copy: Copy, visibility: AssetVisibility) {
    return !!copy && !copy.deletedAt && !copy.isEdited && copy.visibility === visibility;
  }

  private async discard(path: string) {
    await this.storageRepository.unlink(path).catch(() => {});
  }

  /** Puts the copy under the original, in the original's stack when it has one. The original stays on top. */
  private async stack(auth: AuthDto, { id, visibility }: Original, copyId: string): Promise<string | null> {
    const [original, copy] = await Promise.all([this.getCopy(id), this.getCopy(copyId)]);
    // The locked folder shows every photo by itself, and moving one of a stack out of it would split the stack.
    if (!original || !copy || original.deletedAt || visibility === AssetVisibility.Locked) {
      return null;
    }
    if (copy.stackId) {
      return copy.stackId;
    }

    let stackId = original.stackId;
    if (stackId) {
      await this.assetRepository.update({ id: copyId, stackId });
      await this.eventRepository.emit('StackUpdate', { stackId, userId: auth.user.id });
    } else {
      const stack = await this.stackRepository.create({ ownerId: auth.user.id }, [id, copyId], auth.user.id);
      stackId = stack.id;
      await this.eventRepository.emit('StackCreate', { stackId, userId: auth.user.id });
    }
    this.resourceRepository.send({ userIds: [auth.user.id], changed: [Resource.stacks(), Resource.asset({ id })] });
    return stackId;
  }
}
