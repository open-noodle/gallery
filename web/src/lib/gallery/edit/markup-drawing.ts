import { bendsOf } from '#lib/gallery/edit/lens.ts';
import {
  appFont,
  drawMarks,
  isHighlight,
  isLens,
  loadMarkAssets,
  photoMatrix,
  type Layer,
  type View,
} from '#lib/gallery/edit/markup.ts';
import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
import type { AssetMarkupDto, MarkupMark } from '@immich/sdk';

/** The largest picture the server takes, along its long edge and as base64. */
const MAX_EDGE = 4096;
const MAX_LENGTH = 4_400_000;

/** The photo on screen, straightened by `degrees`. */
export const currentView = (degrees: number): View => {
  const { previewImageSize, mirrorHorizontal, mirrorVertical, normalizedRotation: rotation } = transformManager;
  return { ...previewImageSize, degrees, mirrorHorizontal, mirrorVertical, rotation };
};

const toBase64 = (file: Blob) =>
  new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.addEventListener('load', () => resolve((reader.result as string).split(',', 2)[1]));
    reader.addEventListener('error', () => reject(reader.error!));
    reader.readAsDataURL(file);
  });

const drawPicture = async (marks: MarkupMark[], view: View, layer: Layer, longEdge: number): Promise<string> => {
  for (let edge = longEdge; ; edge *= 0.75) {
    const scale = edge / Math.max(view.width, view.height);
    const width = Math.max(Math.round(view.width * scale), 1);
    const height = Math.max(Math.round(view.height * scale), 1);
    const canvas = new OffscreenCanvas(width, height);
    const context = canvas.getContext('2d')!;
    context.setTransform(...photoMatrix(view, width));
    drawMarks(context, marks, view, layer, appFont());
    const picture = await toBase64(await canvas.convertToBlob({ type: 'image/png' }));
    if (picture.length <= MAX_LENGTH) {
      return picture;
    }
  }
};

/** The marks with the pictures of them that the server lays on the photo: only this device has the fonts. */
export const drawMarkup = async (marks: MarkupMark[], degrees: number): Promise<AssetMarkupDto> => {
  const view = currentView(degrees);
  await loadMarkAssets(marks);
  const { width, height } = transformManager.originalImageSize;
  const longEdge = Math.min(Math.max(width, height) || MAX_EDGE, MAX_EDGE);
  const [highlight, ink] = await Promise.all([
    marks.some((mark) => isHighlight(mark)) ? drawPicture(marks, view, 'highlight', longEdge) : undefined,
    drawPicture(marks, view, 'ink', longEdge),
  ]);
  // The server knows no lenses, only what they bend.
  return {
    marks: marks.map((mark) => (isLens(mark) ? { ...mark, bends: bendsOf(mark, view) } : mark)),
    highlight,
    ink,
  };
};
