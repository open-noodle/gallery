import { greyFace, greyWithin } from '@immich/native-core';

/**
Library Cleanup: an image's pixels flattened onto black and reduced to one grey byte each, with the long edge
shrunk to at most `size`, for sharpness and exposure scoring.
*/
export const readGreyscalePixels = (
  input: string,
  size: number,
): Promise<{ data: Buffer; width: number; height: number }> => greyWithin(input, size);

/**
Person covers: one face cut from `input` and reduced to `size` × `size` grey bytes, flattened onto black, for
sharpness and exposure scoring. The box is in the coordinates of the `source` image face detection stored, and is
scaled to the decoded image as the face thumbnail crop is.
*/
export const readFaceGreyscalePixels = async (
  input: string,
  box: { x1: number; y1: number; x2: number; y2: number },
  source: { width: number; height: number },
  size: number,
): Promise<Buffer> => {
  const { x1, y1, x2, y2 } = box;
  const face = { x1, y1, x2, y2, sourceWidth: source.width, sourceHeight: source.height };
  const { data } = await greyFace(input, face, size);
  return data;
};
