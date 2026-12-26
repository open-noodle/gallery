import type { Face } from 'src/repositories/machine-learning.repository.js';

/** What the machine learning server says about a photo. One from before the lenses leaves out the landmarks. */
type Detected = {
  imageWidth: number;
  imageHeight: number;
  faces: (Pick<Face, 'boundingBox'> & { landmarks?: number[][] })[];
};

/** Enough for a group photo; the server takes at most this many lenses for one photo. */
const MAX_FACES = 20;
/** Where the eyes of a face that looks at the camera are in the box around it. */
const EYES = { left: 0.3, right: 0.7, down: 0.42 };

const isPlace = (place?: number[]): place is [number, number] =>
  place?.length === 2 && place.every((value) => Number.isFinite(value));

/** The eyes of every face, the largest first, as parts of the photo: x, y, x, y. */
export const findEyes = ({ imageWidth, imageHeight, faces }: Detected): { eyes: number[] }[] => {
  const size = ({ boundingBox: { x1, y1, x2, y2 } }: Detected['faces'][number]) => (x2 - x1) * (y2 - y1);
  return faces
    .toSorted((a, b) => size(b) - size(a))
    .slice(0, MAX_FACES)
    .map(({ boundingBox: { x1, y1, x2, y2 }, landmarks }) => {
      const [left, right] = landmarks ?? [];
      const places =
        isPlace(left) && isPlace(right)
          ? [...left, ...right]
          : [
              x1 + (x2 - x1) * EYES.left,
              y1 + (y2 - y1) * EYES.down,
              x1 + (x2 - x1) * EYES.right,
              y1 + (y2 - y1) * EYES.down,
            ];
      return { eyes: places.map((value, i) => value / (i % 2 === 0 ? imageWidth : imageHeight)) };
    })
    .filter(({ eyes }) => eyes.every((value) => Number.isFinite(value)));
};
