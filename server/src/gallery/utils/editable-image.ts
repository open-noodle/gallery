import { BadRequestException } from '@nestjs/common';
import { AssetEditAction, type AssetEditActionItem } from 'src/dtos/editing.dto.js';
import { AssetType } from 'src/enum.js';
import type { AssetRepository } from 'src/repositories/asset.repository.js';
import type { ImageDimensions } from 'src/types.js';
import { isPanorama } from 'src/utils/asset.util.js';

type EditAsset = NonNullable<Awaited<ReturnType<AssetRepository['getForEdit']>>>;

/** The same images Immich lets you edit (AssetService.editAsset). */
export function requireEditableImage(asset: EditAsset | undefined): asserts asset is EditAsset {
  if (!asset) {
    throw new BadRequestException('Asset not found');
  }

  if (asset.type !== AssetType.Image) {
    throw new BadRequestException('Only images can be adjusted');
  }

  if (asset.livePhotoVideoId) {
    throw new BadRequestException('Adjusting live photos is not supported');
  }

  if (isPanorama(asset)) {
    throw new BadRequestException('Adjusting panorama images is not supported');
  }

  const extension = asset.originalPath?.toLowerCase();
  if (extension?.endsWith('.gif') || extension?.endsWith('.svg')) {
    throw new BadRequestException('Adjusting GIF or SVG images is not supported');
  }
}

/** The same rule for a crop as Immich's: it comes first and lies within the photo. */
export const requireCropInBounds = (edits: AssetEditActionItem[], { width, height }: ImageDimensions) => {
  const index = edits.findIndex(({ action }) => action === AssetEditAction.Crop);
  const crop = edits[index];
  if (crop?.action !== AssetEditAction.Crop) {
    return;
  }
  if (index !== 0) {
    throw new BadRequestException('Crop action must be the first edit action');
  }
  if (!width || !height) {
    throw new BadRequestException('Asset dimensions are not available for editing');
  }
  const { parameters } = crop;
  if (parameters.x + parameters.width > width || parameters.y + parameters.height > height) {
    throw new BadRequestException('Crop parameters are out of bounds');
  }
};
