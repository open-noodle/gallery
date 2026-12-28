import { PersistedLocalStorage } from '#lib/utils/persisted.ts';
import { getContext, setContext } from 'svelte';

/** Height of a row of photos in All, smallest first. The middle one is what Immich uses. */
const ROW_HEIGHTS = {
  desktop: [100, 160, 235, 320, 420],
  phone: [56, 76, 100, 150, 220],
} as const;

const LARGEST = ROW_HEIGHTS.desktop.length - 1;
const DEFAULT_SIZE = 2;
/** Width of most photos, by their height. */
const LANDSCAPE = 3 / 2;
/** A photo this wide has the row to itself: it is stretched to fill it, and a larger size would look the same. */
const FILLS_ROW = 0.7;

const { desktop } = ROW_HEIGHTS;
/** Kept as a height, not as a position in the list: the choice still means the same when a size is added. */
const isStored = (value: unknown): value is number =>
  typeof value === 'number' && value >= desktop[0] && value <= desktop[LARGEST];
const sizeOf = (stored: number) => {
  const distances = desktop.map((height) => Math.abs(height - stored));
  return distances.indexOf(Math.min(...distances));
};

type Point = { x: number; y: number };

/** How large the photos in All are, chosen per browser. 0 is the smallest. */
export class PhotoSize {
  readonly #stored = new PersistedLocalStorage<number>('gallery-photo-size', desktop[DEFAULT_SIZE], {
    valid: isStored,
  });
  #chosen = $state(sizeOf(this.#stored.current));
  #heights = $state.raw<readonly number[]>(ROW_HEIGHTS.desktop);
  #width = $state(0);

  /** The largest size that still looks different at this width. */
  readonly largest = $derived.by(() => {
    const filling = this.#heights.findIndex((height) => height * LANDSCAPE >= this.#width * FILLS_ROW);
    return this.#width === 0 || filling === -1 ? LARGEST : Math.max(DEFAULT_SIZE, filling);
  });
  readonly size = $derived(Math.min(this.#chosen, this.largest));
  readonly rowHeight = $derived(this.#heights[this.size]);
  /** Larger than thumbnails are made for: worth the sharper rendition. */
  readonly isLarge = $derived(this.size > DEFAULT_SIZE);

  /** What the user picked. Unlike `size` it does not follow the window. */
  get chosen() {
    return this.#chosen;
  }

  /** Where on the screen the last change was asked for, when it was by pinching. */
  at: Point | undefined;

  set(size: number, at?: Point) {
    const next = Math.min(this.largest, Math.max(0, size));
    if (next !== this.size) {
      this.at = at;
      this.#chosen = next;
      this.#stored.current = desktop[next];
    }
  }

  /** The grid the photos are in. */
  fit(width: number, isPhone: boolean) {
    this.#width = width;
    this.#heights = ROW_HEIGHTS[isPhone ? 'phone' : 'desktop'];
  }

  reset() {
    this.#chosen = DEFAULT_SIZE;
    this.#stored.current = desktop[DEFAULT_SIZE];
  }
}

export const photoSize = new PhotoSize();

const SIZED = Symbol('sized-photos');
/** For the timeline: its photos follow the size. Photos elsewhere, as in search results, have sizes of their own. */
export const sizePhotos = () => setContext(SIZED, true);
export const hasSizedPhotos = () => getContext<true | undefined>(SIZED) ?? false;
