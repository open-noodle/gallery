type Size = { width: number; height: number };

/** The most a photo can be straightened, in degrees either way. A quarter turn does the rest. */
export const MAX_STRAIGHTEN = 45;

/**
How far a photo is enlarged when it is turned by `degrees`, so that it still fills its own frame: `straighten_factors` in
native/crates/native_core/src/gallery.rs, which draws the saved photo. All three copies run
native/crates/native_core/tests/fixtures/straighten.csv.
*/
export const straightenZoom = ({ width, height }: Size, degrees: number) => {
  const angle = (degrees * Math.PI) / 180;
  return Math.cos(angle) + Math.max(width / height, height / width) * Math.abs(Math.sin(angle));
};

/**
Shows an image straightened inside its own frame. It goes last in a `transform`, because the server straightens before it
mirrors. The clip is the frame in the coordinates of the untouched image: what is turned out of it is cut off.
*/
export const straightenStyle = (size: Size, degrees: number): { transform: string; clipPath?: string } => {
  if (degrees === 0 || !(size.width > 0 && size.height > 0)) {
    return { transform: '' };
  }
  const zoom = straightenZoom(size, degrees);
  const angle = (degrees * Math.PI) / 180;
  const [cos, sin] = [Math.cos(angle) / zoom, Math.sin(angle) / zoom];
  const corners = [
    [-1, -1],
    [1, -1],
    [1, 1],
    [-1, 1],
  ].map(([right, down]) => {
    const [x, y] = [(right * size.width) / 2, (down * size.height) / 2];
    const across = 50 + ((x * cos + y * sin) / size.width) * 100;
    const along = 50 + ((y * cos - x * sin) / size.height) * 100;
    return `${across.toFixed(3)}% ${along.toFixed(3)}%`;
  });
  return { transform: `rotate(${degrees}deg) scale(${zoom.toFixed(6)})`, clipPath: `polygon(${corners.join(', ')})` };
};

type Edge = { x: number; y: number; weight: number; isFlat: boolean };

/** Auto looks no further than this: what leans more is meant to, or needs a hand on the slider. */
const WIDEST = 15;
const BINS = 720;
/** How much better than usual the lines have to agree before they count as a horizon or a wall. */
const CLEAR = 1.3;

/** The edges that are nearly level or nearly upright: horizons, walls, door frames. */
const findEdges = ({ data, width, height }: ImageData): Edge[] => {
  const light = Float32Array.from(
    { length: width * height },
    (_, i) => 0.2126 * data[i * 4] + 0.7152 * data[i * 4 + 1] + 0.0722 * data[i * 4 + 2],
  );
  const edges: Edge[] = [];
  for (let y = 2; y < height - 2; y++) {
    for (let x = 2; x < width - 2; x++) {
      const i = y * width + x;
      const [above, below] = [i - width, i + width];
      const across =
        2 * (light[i + 1] - light[i - 1]) + light[below + 1] - light[below - 1] + light[above + 1] - light[above - 1];
      const down =
        2 * (light[below] - light[above]) + light[below + 1] - light[above + 1] + light[below - 1] - light[above - 1];
      const strength = Math.hypot(across, down);
      const isFlat = Math.abs(down) > 2.5 * Math.abs(across);
      if (strength > 24 && (isFlat || Math.abs(across) > 2.5 * Math.abs(down))) {
        edges.push({ x: x - width / 2, y: y - height / 2, weight: Math.min(strength, 160), isFlat });
      }
    }
  }
  return edges;
};

/** How well the edges line up along rows and columns once the photo is turned: high when a line falls into one row. */
const agreement = (edges: Edge[], degrees: number) => {
  const angle = (degrees * Math.PI) / 180;
  const [cos, sin] = [Math.cos(angle), Math.sin(angle)];
  const rows = new Float32Array(BINS);
  const columns = new Float32Array(BINS);
  for (const { x, y, weight, isFlat } of edges) {
    const place = BINS / 2 + (isFlat ? y * cos + x * sin : x * cos - y * sin) * 1.4;
    const bin = Math.floor(place);
    const target = isFlat ? rows : columns;
    target[bin] += weight * (1 - (place - bin));
    target[bin + 1] += weight * (place - bin);
  }
  let sum = 0;
  for (let i = 0; i < BINS; i++) {
    sum += rows[i] ** 2 + columns[i] ** 2;
  }
  return sum;
};

/** The degrees that make a photo's horizon or walls straight, or `undefined` when nothing in it says which way is up. */
export const findStraighten = (sample: ImageData): number | undefined => {
  const edges = findEdges(sample);
  const tried = Array.from({ length: WIDEST * 4 + 1 }, (_, index) => {
    const degrees = index / 2 - WIDEST;
    return { degrees, score: agreement(edges, degrees) };
  });
  let best = tried[0];
  for (const each of tried) {
    if (each.score > best.score) {
      best = each;
    }
  }
  const usual = tried.map(({ score }) => score).sort((a, b) => a - b)[Math.floor(tried.length / 2)];
  const middle = best.degrees;
  for (let step = -4; step <= 4; step++) {
    const degrees = middle + step / 10;
    const score = agreement(edges, degrees);
    if (score > best.score) {
      best = { degrees, score };
    }
  }
  // `+ 0` because -0 would count as a change.
  return usual > 0 && best.score / usual >= CLEAR ? Math.round(best.degrees * 10) / 10 + 0 : undefined;
};
