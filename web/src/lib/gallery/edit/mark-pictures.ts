import type { LENS_ART } from '#lib/gallery/edit/lens-art.ts';
import { getBaseUrl } from '@immich/sdk';

/** The pictures that marks show, by their id: uploaded stickers, and what the lenses are made of. */
const stickers = new Map<string, HTMLImageElement>();
const art = new Map<string, HTMLImageElement>();

export type LensArt = keyof typeof LENS_ART;

const load = async (source: string) => {
  const image = new Image();
  image.src = source;
  await image.decode();
  return image;
};

export const stickerPicture = (id: string | undefined) => (id ? stickers.get(id) : undefined);
export const lensArt = (id: LensArt) => art.get(id);
export const hasLensArt = () => art.size > 0;

export const stickerUrl = (id: string) => `${getBaseUrl()}/stickers/${id}`;

/** The stickers a photo keeps itself: whoever put them there may have deleted them. */
export const addStickerPictures = async (pictures: { id: string; data: string }[]) => {
  await Promise.all(
    pictures.map(async ({ id, data }) => stickers.set(id, await load(`data:image/png;base64,${data}`))),
  );
};

/** Loads the uploaded stickers that are not here yet. */
export const loadStickerPictures = async (ids: Iterable<string>) => {
  const missing = [...new Set(ids)].filter((id) => !stickers.has(id));
  await Promise.all(missing.map(async (id) => stickers.set(id, await load(stickerUrl(id)))));
};

let loading: Promise<void> | undefined;
export const loadLensArt = () => {
  loading ??= import('#lib/gallery/edit/lens-art.ts')
    .then(async ({ LENS_ART }) => {
      await Promise.all(
        Object.entries(LENS_ART).map(async ([id, [width, height, svg]]) => {
          const file = `<svg xmlns="http://www.w3.org/2000/svg" width="${width * 4}" height="${height * 4}" viewBox="0 0 ${width} ${height}">${svg}</svg>`;
          art.set(id as LensArt, await load(`data:image/svg+xml,${encodeURIComponent(file)}`));
        }),
      );
    })
    .catch((error: unknown) => {
      loading = undefined;
      throw error;
    });
  return loading;
};
