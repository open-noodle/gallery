import { pageOf, type CollageDesign, type CollagePhoto } from '#lib/gallery/create/collage-draw.ts';
import {
  BACKGROUNDS,
  MAX_PHOTOS,
  MAX_ZOOM,
  MIN_PHOTOS,
  SHAPES,
  START_VIEW,
  arrange,
  dragView,
  getFrames,
  getLines,
  suggestLayout,
  type Line,
  type Point,
  type Size,
  type View,
} from '#lib/gallery/create/collage.ts';
import type { AssetResponseDto } from '@immich/sdk';
import { SvelteMap } from 'svelte/reactivity';

const sizeOf = ({ width, height }: AssetResponseDto): Size =>
  width && height ? { width, height } : { width: 1, height: 1 };

/** How near its place a moved line or title returns to it, in parts of the page. */
const SNAP = 0.015;

/** One collage while it is made: which photo is in which frame, and how the page looks. */
export class CollageEditor {
  readonly photos: AssetResponseDto[];
  readonly images = new SvelteMap<string, HTMLImageElement>();

  /** Ids in the order of the frames. */
  chosen = $state<string[]>([]);
  selected = $state<number>();
  design = $state<CollageDesign>({
    layoutId: '',
    ratio: SHAPES[0].ratio,
    gap: 14,
    corners: 0,
    background: BACKGROUNDS[0],
    title: '',
  });
  #views = new SvelteMap<string, View>();

  frames = $derived(getFrames(this.design.layoutId, this.chosen.length, pageOf(this.design)));
  lines = $derived(getLines(this.design.layoutId, this.chosen.length, pageOf(this.design)));
  canAdd = $derived(this.chosen.length < MAX_PHOTOS);
  canRemove = $derived(this.chosen.length > MIN_PHOTOS);
  drawn: CollagePhoto[] = $derived(this.chosen.map((id) => ({ image: this.images.get(id), view: this.viewOf(id) })));

  constructor(photos: AssetResponseDto[], count: number) {
    this.photos = photos;
    const start = photos.slice(0, count);
    const { layoutId, order } = suggestLayout(
      start.map((photo) => sizeOf(photo)),
      pageOf(this.design),
    );
    this.design.layoutId = layoutId;
    this.chosen = order.map((index) => start[index].id);
  }

  viewOf(id: string) {
    return this.#views.get(id) ?? START_VIEW;
  }

  setLayout(layoutId: string) {
    this.design.layoutId = layoutId;
    this.design.cuts = undefined;
    this.#arrange(this.chosen);
  }

  select(index: number) {
    this.selected = this.selected === index ? undefined : index;
  }

  /** A tap in the strip: puts the photo in the selected frame, or else adds it to the page or takes it off. */
  choose(id: string) {
    const from = this.chosen.indexOf(id);
    const to = this.selected;
    if (to !== undefined && from !== to) {
      const next = [...this.chosen];
      if (from !== -1) {
        next[from] = next[to];
      }
      next[to] = id;
      this.chosen = next;
      this.selected = undefined;
      return;
    }
    if (from === -1) {
      if (this.canAdd) {
        this.#arrange([...this.chosen, id]);
      }
      return;
    }
    this.remove(from);
  }

  remove(index: number) {
    if (this.canRemove) {
      this.#arrange(this.chosen.filter((_, other) => other !== index));
    }
  }

  zoom(index: number, zoom: number) {
    const id = this.chosen[index];
    this.#views.set(id, { ...this.viewOf(id), zoom: Math.min(MAX_ZOOM, Math.max(1, zoom)) });
  }

  /** Moves the photo inside its frame, by units of the page. */
  drag(index: number, by: { x: number; y: number }) {
    const id = this.chosen[index];
    const image = this.images.get(id);
    if (image) {
      const size = { width: image.naturalWidth, height: image.naturalHeight };
      this.#views.set(id, dragView(size, this.frames[index], this.viewOf(id), by));
    }
  }

  /** Moves a line of the grid, held where a photo beside it would get too narrow. */
  moveLine({ id, start, min, max }: Line, to: number) {
    const at = Math.abs(to - start) < SNAP ? start : Math.min(max, Math.max(min, to));
    this.design.cuts = { ...this.design.cuts, [id]: at };
  }

  /** Puts the middle of the title at a point of the page, in parts of it. */
  moveTitle({ x, y }: Point) {
    const hold = (value: number) => (Math.abs(value - 0.5) < SNAP ? 0.5 : Math.min(0.96, Math.max(0.04, value)));
    this.design.titlePlace = 'free';
    this.design.titleAt = { x: hold(x), y: hold(y) };
  }

  #arrange(ids: string[]) {
    if (ids.length !== this.chosen.length) {
      // Another number of photos has other lines.
      this.design.cuts = undefined;
    }
    const sizes = ids.map((id) => sizeOf(this.photos.find((photo) => photo.id === id)!));
    const frames = getFrames(this.design.layoutId, ids.length, pageOf(this.design));
    this.chosen = arrange(sizes, frames).order.map((index) => ids[index]);
    this.selected = undefined;
  }
}
