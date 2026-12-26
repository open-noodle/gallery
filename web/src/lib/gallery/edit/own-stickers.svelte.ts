import { loadStickerPictures } from '#lib/gallery/edit/mark-pictures.ts';
import { createSticker, deleteSticker, getStickers } from '@immich/sdk';

/** The server takes no larger sticker, in pixels and as base64. */
const MAX_EDGE = 512;
const MAX_LENGTH = 1_200_000;

/** Halved step by step: made much smaller at once, a picture loses its thin lines. */
const shrink = (image: HTMLImageElement, width: number, height: number) => {
  let source: HTMLImageElement | OffscreenCanvas = image;
  let [fromWidth, fromHeight] = [image.naturalWidth, image.naturalHeight];
  for (;;) {
    const isLast = fromWidth <= width * 2;
    const canvas: OffscreenCanvas = isLast
      ? new OffscreenCanvas(width, height)
      : new OffscreenCanvas(Math.ceil(fromWidth / 2), Math.ceil(fromHeight / 2));
    canvas.getContext('2d')!.drawImage(source, 0, 0, canvas.width, canvas.height);
    if (isLast) {
      return canvas;
    }
    [source, fromWidth, fromHeight] = [canvas, canvas.width, canvas.height];
  }
};

const toPng = async (file: File): Promise<string> => {
  const url = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    const longEdge = Math.max(image.naturalWidth, image.naturalHeight);
    for (let edge = Math.min(longEdge, MAX_EDGE); ; edge *= 0.8) {
      const canvas = shrink(
        image,
        Math.max(Math.round((image.naturalWidth * edge) / longEdge), 1),
        Math.max(Math.round((image.naturalHeight * edge) / longEdge), 1),
      );
      const file = await canvas.convertToBlob({ type: 'image/png' });
      const bytes = new Uint8Array(await file.arrayBuffer());
      let binary = '';
      for (let i = 0; i < bytes.length; i += 32_768) {
        binary += String.fromCodePoint(...bytes.subarray(i, i + 32_768));
      }
      const picture = btoa(binary);
      if (picture.length <= MAX_LENGTH) {
        return picture;
      }
    }
  } finally {
    URL.revokeObjectURL(url);
  }
};

/** The stickers someone uploaded, the newest first. They are on the server, so every device has them. */
class OwnStickers {
  ids = $state.raw<string[]>([]);
  isLoaded = $state(false);

  async load() {
    const stickers = await getStickers();
    this.ids = stickers.map(({ id }) => id);
    this.isLoaded = true;
  }

  async upload(file: File): Promise<string> {
    const { id } = await createSticker({ stickerCreateDto: { picture: await toPng(file) } });
    await loadStickerPictures([id]);
    this.ids = [id, ...this.ids.filter((each) => each !== id)];
    return id;
  }

  /** Photos it is on keep it. */
  async remove(id: string) {
    await deleteSticker({ id });
    this.ids = this.ids.filter((each) => each !== id);
  }
}

export const ownStickers = new OwnStickers();
