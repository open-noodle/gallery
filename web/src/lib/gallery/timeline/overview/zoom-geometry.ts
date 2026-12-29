/**
The zoom between Years, Months and All as one camera move. What stands for the same thing in both views (a year card
and its months, a photo on a card and in the grid) stays on top of itself all the way, so the two views need no more
than a point to zoom around and a factor. Everything here is in pixels from the top left corner of the view.
*/

export type Rect = { left: number; top: number; width: number; height: number };
/** Scales by `scale`, then moves by `x` and `y`. */
export type Move = { scale: number; x: number; y: number };

export const STILL: Move = { scale: 1, x: 0, y: 0 };

/** Less than this does not read as a zoom. */
const LEAST_ZOOM = 1.3;
const MOST_ZOOM = 5;
const STEPS = 40;
/**
Cut off the top of both views as they zoom. What ends right above the screen, a row of photos or a card, otherwise
shows through as a flickering line: scaled, it reaches a fraction of a pixel into view.
*/
export const TOP_TRIM = 2;

const middle = ({ left, top, width, height }: Rect) => ({ x: left + width / 2, y: top + height / 2 });

export const compose = (outer: Move, inner: Move): Move => ({
  scale: outer.scale * inner.scale,
  x: outer.scale * inner.x + outer.x,
  y: outer.scale * inner.y + outer.y,
});

export const invert = ({ scale, x, y }: Move): Move => ({ scale: 1 / scale, x: -x / scale, y: -y / scale });

export const zoomAround = (point: { x: number; y: number }, scale: number): Move => ({
  scale,
  x: point.x * (1 - scale),
  y: point.y * (1 - scale),
});

/** What brings `near`, in the farther view, to where `deep` is in the nearer one. */
export const moveBetween = (near: Rect, deep: Rect): Move => {
  const ratio = Math.sqrt((deep.width * deep.height) / (near.width * near.height));
  const scale = Math.min(MOST_ZOOM, Math.max(LEAST_ZOOM, ratio));
  const [from, to] = [middle(near), middle(deep)];
  return { scale, x: to.x - from.x * scale, y: to.y - from.y * scale };
};

/** Part of a move. Zooms by equal factors in equal steps, which is what looks steady. */
export const partOf = ({ scale, x, y }: Move, part: number): Move => {
  if (scale === 1) {
    return { scale, x: x * part, y: y * part };
  }
  return zoomAround({ x: x / (1 - scale), y: y / (1 - scale) }, scale ** part);
};

/** Starts gently, so it takes over from the drift without a jolt, and settles long. */
export const settle = (time: number) => 1 - (1 - time) ** 4 * (1 + 4 * time);

const mix = (from: number, to: number, part: number) => from + (to - from) * part;
const clamp = (value: number) => Math.min(1, Math.max(0, value));

const css = ({ scale, x, y }: Move) => `matrix(${scale}, 0, 0, ${scale}, ${x}, ${y})`;

export type ZoomFrames = { farther: Keyframe[]; nearer: Keyframe[] };

/**
The frames of both views. The farther view (Years beside Months) lies below the nearer one, which grows out of `near` or
shrinks into it. The farther view fades where the nearer one covers almost everything, or its cards would show as a thin line around.
*/
export const zoomFrames = ({
  near,
  deep,
  view,
  inwards,
  drift = STILL,
  radius = 20,
  top: pinned = 0,
  whole = false,
}: {
  near: Rect;
  deep: Rect;
  view: { width: number; height: number };
  inwards: boolean;
  /** Where the old view has drifted to while the new one was loading. */
  drift?: Move;
  radius?: number;
  /** Height of what stays put above both views. */
  top?: number;
  /** The nearer view is never cut to `deep`: for the same view at another size. */
  whole?: boolean;
}): ZoomFrames => {
  const full = moveBetween(near, deep);
  const start = whole ? { left: 0, top: pinned, ...view } : deep;
  const farther: Keyframe[] = [];
  const nearer: Keyframe[] = [];
  for (let step = 0; step <= STEPS; step++) {
    const offset = step / STEPS;
    const done = settle(offset);
    /** 0 with the farther view in place, 1 with the nearer one. */
    const depth = inwards ? done : 1 - done;
    const drifted = partOf(drift, 1 - done);
    const camera = partOf(full, depth);
    const [far, close] = [camera, compose(camera, invert(full))].map((move) => compose(drifted, move));

    // Larger than its place while zoomed in, so cut to it.
    const { scale, x, y } = far;
    farther.push({
      offset,
      transformOrigin: '0 0',
      transform: css(far),
      opacity: clamp((0.92 - depth) / 0.3),
      clipPath: `path("${roundedRect(-x / scale, Math.max(TOP_TRIM, -y / scale), (view.width - x) / scale, (view.height - y) / scale, 0)}")`,
    });

    const top = mix(Math.max(TOP_TRIM, start.top), Math.max(TOP_TRIM, pinned), depth);
    const bottom = mix(start.top + start.height, view.height, depth);
    const left = mix(start.left, 0, depth);
    const right = mix(start.left + start.width, view.width, depth);
    const corner = mix(radius, 0, clamp((depth - 0.7) / 0.3));
    nearer.push({
      offset,
      transformOrigin: '0 0',
      transform: css(close),
      opacity: clamp(depth / 0.4),
      clipPath: `path("${roundedRect(left, top, right, bottom, corner)}")`,
    });
  }
  return { farther, nearer };
};

const roundedRect = (left: number, top: number, right: number, bottom: number, radius: number) => {
  const r = Math.max(0, Math.min(radius, (right - left) / 2, (bottom - top) / 2));
  const arc = (x: number, y: number) => `A${r} ${r} 0 0 1 ${x} ${y}`;
  return [
    `M${left + r} ${top}`,
    `L${right - r} ${top}`,
    arc(right, top + r),
    `L${right} ${bottom - r}`,
    arc(right - r, bottom),
    `L${left + r} ${bottom}`,
    arc(left, bottom - r),
    `L${left} ${top + r}`,
    arc(left + r, top),
    'Z',
  ].join(' ');
};
