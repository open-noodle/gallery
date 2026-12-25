/**
A hovered timeline photo lifts out of the grid (motion.css). Two things here keep that lift tidy:

- **Grow where there is room.** The timeline's scroll area clips at its edges (beside the filter panel,
  under the scrubber, at the top and bottom of the view), so a photo growing from its centre lost its
  outer strip there. On entering a photo, its zoom is anchored on any edge too close to the scroll
  area's (`--gallery-lift-origin`), so it grows only toward the open side.
- **Settle smoothly.** The rules raising the photo's clipping and stacking ancestors key off `:hover`,
  so on leaving they dropped at once while the photo was still shrinking back: it was cut off and sank
  behind its neighbours mid-way, which read as a jump. `data-motion-settling` stays on the photo until
  the shrink has finished, and motion.css keeps the ancestors raised for it too.
- **Never cover a date.** A photo in a day's first row grows up toward the day's date. Where it reaches the
  date, the date moves up too (`data-motion-title-lift` + `--gallery-title-lift` on the day), within its
  own header. No other date moves: the photo grows a little less (`--gallery-lift-scale`) where a full
  lift would reach one above, below or beside it.
*/
import { prefersReducedMotion } from '#lib/gallery/motion/tokens.ts';

const THUMBNAIL = '[data-thumbnail-focus-container]';
export const SETTLING_ATTR = 'data-motion-settling';
export const ORIGIN_VAR = '--gallery-lift-origin';
export const SCALE_VAR = '--gallery-lift-scale';
export const TITLE_LIFT_ATTR = 'data-motion-title-lift';
export const TITLE_LIFT_VAR = '--gallery-title-lift';

/** A day of the timeline: its header with the date, then the image grid. The test id is upstream's (Month.svelte). */
export const DAY = 'section[data-testid="timeline-day"]';

/** The least space kept between a lifted photo and a date. */
export const DATE_GAP = 4;

/** The width of the checkbox that opens before a hovered day's date (w-8 in Month.svelte). */
const CHECKBOX_WIDTH = 32;

/** The hover scale in motion.css. */
export const LIFT_SCALE = 1.1;

/** As long as the shrink back in motion.css, plus a frame. */
export const SETTLE_MS = 420;

type Box = Pick<DOMRect, 'left' | 'top' | 'right' | 'bottom' | 'width' | 'height'>;

/**
The transform-origin that keeps a photo growing by `scale` inside `clip`: anchored on each side whose
edge is closer than the growth, centred otherwise (and centred when both sides of an axis are tight,
where nothing would help).
*/
export const liftOrigin = (photo: Box, clip: Box, scale = LIFT_SCALE): string => {
  const axis = (size: number, before: number, after: number, start: string, end: string) => {
    const grow = (size * (scale - 1)) / 2;
    const tightStart = before < grow;
    const tightEnd = after < grow;
    if (tightStart === tightEnd) {
      return 'center';
    }
    return tightStart ? start : end;
  };
  const x = axis(photo.width, photo.left - clip.left, clip.right - photo.right, 'left', 'right');
  const y = axis(photo.height, photo.top - clip.top, clip.bottom - photo.bottom, 'top', 'bottom');
  return `${x} ${y}`;
};

/** The nearest ancestor that clips its overflow (the timeline's scroll area), or the viewport. */
const clipBox = (element: Element): Box => {
  for (let parent = element.parentElement; parent; parent = parent.parentElement) {
    const { overflowX, overflowY } = getComputedStyle(parent);
    if (/auto|scroll|hidden|clip/.test(overflowX + overflowY) && !parent.matches('[data-image-grid]')) {
      return parent.getBoundingClientRect();
    }
  }
  return { left: 0, top: 0, right: innerWidth, bottom: innerHeight, width: innerWidth, height: innerHeight };
};

/** The share of a photo's growth that goes up from `origin`: half from the centre, all from the bottom. */
const upwardShare = (origin: string): number => {
  if (origin.endsWith(' bottom')) {
    return 1;
  }
  return origin.endsWith(' top') ? 0 : 0.5;
};

/** The share of a photo's growth that goes left from `origin`. */
const leftwardShare = (origin: string): number => {
  if (origin.startsWith('left ')) {
    return 0;
  }
  return origin.startsWith('right ') ? 1 : 0.5;
};

/** How far a photo's top edge rises when it grows by `scale` from `origin`. */
export const topEdgeRise = (origin: string, height: number, scale = LIFT_SCALE): number =>
  height * (scale - 1) * upwardShare(origin);

/** The hover scale, reduced where a full one would grow past the free space `above` or `below` the photo. */
export const liftScale = (origin: string, height: number, above: number, below: number): number => {
  const up = upwardShare(origin);
  const growth = Math.min(
    height * (LIFT_SCALE - 1),
    up > 0 ? above / up : Infinity,
    up < 1 ? below / (1 - up) : Infinity,
  );
  return 1 + Math.max(0, growth) / height;
};

const leaving = (event: MouseEvent, thumbnail: Element) =>
  !(event.relatedTarget instanceof Node && thumbnail.contains(event.relatedTarget));

type DateSpace = { text: Box; above: number; below: number };

/**
Where a day's date sits: its text, and the free space above it (inside the header) and below it (to the
photos). Measured against the header, which moves with the date, so a date still easing back reads the same.
*/
const dateSpace = (day: Element): DateSpace | undefined => {
  const header = day.firstElementChild;
  const title = header?.querySelector('[title]');
  if (!header || !title) {
    return;
  }
  const range = document.createRange();
  range.selectNodeContents(title);
  const text = range.getBoundingClientRect();
  const box = header.getBoundingClientRect();
  return { text, above: text.top - box.top, below: box.bottom - text.bottom };
};

/** Whether a photo grown in full overlaps its own day's date, counting the checkbox that pushes it along on hover. */
const reachesDate = (rect: Box, day: Element, origin: string, text: Box): boolean => {
  const header = day.firstElementChild!;
  const box = header.getBoundingClientRect();
  const length = text.width + CHECKBOX_WIDTH;
  const grow = rect.width * (LIFT_SCALE - 1);
  const leftward = grow * leftwardShare(origin);
  return getComputedStyle(header).direction === 'rtl'
    ? rect.right + grow - leftward > box.right - length
    : rect.left - leftward < box.left + length;
};

/**
The hover scale, reduced where a first-row photo would grow over the date of a day beside it. That date stays
where it is, so the photo either stops at the date's side or passes below it, whichever lets it grow more.
*/
const clearOfDatesBeside = (rect: Box, day: HTMLElement, origin: string, scale: number): number => {
  const top = day.getBoundingClientRect().top;
  const leftward = leftwardShare(origin);
  const up = upwardShare(origin);
  for (const other of day.parentElement?.querySelectorAll<HTMLElement>(`:scope > ${DAY}`) ?? []) {
    if (other === day || Math.abs(other.getBoundingClientRect().top - top) > 1) {
      continue;
    }
    const date = dateSpace(other);
    if (!date) {
      continue;
    }
    const isAfter = date.text.left >= rect.right;
    const room = isAfter ? date.text.left - rect.right : rect.left - date.text.right;
    const toSide = isAfter ? 1 - leftward : leftward;
    const beside = toSide > 0 ? Math.max(0, room) / toSide / rect.width : Infinity;
    const below = up > 0 ? date.below / up / rect.height : Infinity;
    scale = Math.min(scale, 1 + Math.max(beside, below));
  }
  return scale;
};

const onMouseOver = (event: MouseEvent) => {
  const thumbnail = event.target instanceof Element ? event.target.closest<HTMLElement>(THUMBNAIL) : null;
  if (!thumbnail || !leaving(event, thumbnail)) {
    return;
  }
  const rect = thumbnail.getBoundingClientRect();
  const origin = liftOrigin(rect, clipBox(thumbnail));
  thumbnail.style.setProperty(ORIGIN_VAR, origin);

  const day = thumbnail.closest<HTMLElement>(DAY);
  const grid = thumbnail.closest('[data-image-grid]')?.getBoundingClientRect();
  const date = day && dateSpace(day);
  if (!day || !grid || !date) {
    return;
  }
  const firstRow = Math.abs(rect.top - grid.top) <= 1;
  const lastRow = Math.abs(rect.bottom - grid.bottom) <= 1;
  const underDate = firstRow && reachesDate(rect, day, origin, date.text);
  // Below a day's last row comes the header of the next day, built like this one.
  const room = liftScale(
    origin,
    rect.height,
    underDate ? date.above + date.below - DATE_GAP : Infinity,
    lastRow ? date.above - DATE_GAP : Infinity,
  );
  const scale = firstRow ? clearOfDatesBeside(rect, day, origin, room) : room;
  thumbnail.style.setProperty(SCALE_VAR, scale.toFixed(4));

  const rise = topEdgeRise(origin, rect.height, scale);
  if (underDate && rise > 0 && thumbnail.dataset.selected === undefined && !prefersReducedMotion()) {
    day.style.setProperty(TITLE_LIFT_VAR, `${Math.min(rise, date.above).toFixed(1)}px`);
    day.setAttribute(TITLE_LIFT_ATTR, '');
  }
};

const timers = new WeakMap<Element, ReturnType<typeof setTimeout>>();

const onMouseOut = (event: MouseEvent) => {
  const thumbnail = event.target instanceof Element ? event.target.closest(THUMBNAIL) : null;
  if (!thumbnail || !leaving(event, thumbnail)) {
    return;
  }
  // The date eases back down alongside the photo's shrink.
  thumbnail.closest(DAY)?.removeAttribute(TITLE_LIFT_ATTR);
  clearTimeout(timers.get(thumbnail));
  thumbnail.setAttribute(SETTLING_ATTR, '');
  timers.set(
    thumbnail,
    setTimeout(() => {
      thumbnail.removeAttribute(SETTLING_ATTR);
      timers.delete(thumbnail);
    }, SETTLE_MS),
  );
};

/** Installs the document listeners. Returns the uninstaller. */
export const installThumbnailLift = (target: Document = document): (() => void) => {
  target.addEventListener('mouseover', onMouseOver, { passive: true });
  target.addEventListener('mouseout', onMouseOut, { passive: true });
  return () => {
    target.removeEventListener('mouseover', onMouseOver);
    target.removeEventListener('mouseout', onMouseOut);
  };
};
