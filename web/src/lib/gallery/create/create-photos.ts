import { MAX_PHOTOS, MIN_PHOTOS } from '#lib/gallery/create/collage.ts';
import { MAX_FILM_PHOTOS } from '#lib/gallery/create/film.ts';
import { AssetTypeEnum, getAssetInfo, type AssetResponseDto } from '@immich/sdk';

/** Photos to choose from: a whole film. They still fit in a URL and a strip of thumbnails. */
export const MAX_CANDIDATES = MAX_FILM_PHOTOS;
/** Photos on the page when nobody chose how many. */
export const START_COUNT = 4;

// What the page before already had, so opening the collage maker fetches nothing. After a reload the ids are enough.
const known = new Map<string, AssetResponseDto>();

export const photosOnly = <T extends { type: AssetTypeEnum }>(assets: T[]) =>
  assets.filter(({ type }) => type === AssetTypeEnum.Image).slice(0, MAX_CANDIDATES);

export const rememberPhotos = (assets: AssetResponseDto[]) => {
  known.clear();
  for (const asset of assets) {
    known.set(asset.id, asset);
  }
};

/** What a film can be made of. */
export const photosAndVideos = <T extends { type: AssetTypeEnum }>(assets: T[]) =>
  assets.filter(({ type }) => type === AssetTypeEnum.Image || type === AssetTypeEnum.Video).slice(0, MAX_CANDIDATES);

/** The photos that can still be opened: one that was deleted meanwhile does not cost the others. */
export const loadPhotos = async (ids: string[], choose = photosOnly): Promise<AssetResponseDto[]> => {
  const unique = [...new Set(ids)].slice(0, MAX_CANDIDATES);
  const results = await Promise.allSettled(unique.map(async (id) => known.get(id) ?? (await getAssetInfo({ id }))));
  return choose(results.filter((result) => result.status === 'fulfilled').map(({ value }) => value));
};

export const startCount = (available: number, wanted?: number) =>
  Math.min(available, MAX_PHOTOS, Math.max(MIN_PHOTOS, wanted || MAX_PHOTOS));
