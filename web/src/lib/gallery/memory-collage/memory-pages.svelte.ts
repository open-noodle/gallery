import { collagePages, type CollagePhoto } from '#lib/gallery/memory-collage/collage.ts';
import { memoryCollages } from '#lib/gallery/stores/preferences.store.ts';
import { memoryManager } from '#lib/managers/memory-manager.svelte.ts';
import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { AssetTypeEnum, type AssetResponseDto } from '@immich/sdk';
import { DateTime, Interval } from 'luxon';
import { fromStore } from 'svelte/store';

type Current = NonNullable<ReturnType<typeof memoryManager.getCurrent>>;

const toCollagePhoto = ({ width, height, type, localDateTime }: AssetResponseDto): CollagePhoto => ({
  width,
  height,
  isVideo: type === AssetTypeEnum.Video,
  at: Date.parse(localDateTime),
});

const isOn = fromStore(memoryCollages);

/** The slides of the memory that is open. The url names a photo, and its slide is the one that is seen. */
export class MemoryPages {
  /** The player, in pixels. */
  width = $state(0);
  height = $state(0);

  #current: () => Current | undefined;

  readonly #assets = $derived.by(() => this.#current()?.memory.assets ?? []);
  readonly shape = $derived(isOn.current && this.height ? this.width / this.height : 0);
  readonly #pages = $derived(
    collagePages(
      this.#assets.map((asset) => toCollagePhoto(asset)),
      this.shape,
    ),
  );
  readonly count = $derived(this.#pages.length);
  readonly index = $derived.by(() => {
    const photo = this.#assets.findIndex(({ id }) => id === this.#current()?.asset.id);
    return this.#pages.findIndex(({ start, count }) => photo >= start && photo < start + count);
  });
  readonly assets = $derived.by(() => this.#assetsOf(this.index));
  readonly photos = $derived(this.assets.map((asset) => toCollagePhoto(asset)));
  readonly isShared = $derived(this.assets.length > 1);
  readonly key = $derived(this.assets.map(({ id }) => id).join(' '));
  /** Where each slide of the memory is. */
  readonly hrefs = $derived.by(() =>
    this.#pages.map(({ start }) => this.#current()?.getAssetHref(this.#assets[start].id)),
  );
  readonly previousHref = $derived.by(() =>
    this.index > 0 ? this.hrefs[this.index - 1] : this.#current()?.previousHref,
  );
  readonly nextHref = $derived.by(() =>
    this.index < this.count - 1 ? this.hrefs[this.index + 1] : this.#current()?.nextMemory?.href,
  );

  constructor(current: () => Current | undefined) {
    this.#current = current;
  }

  /** The day the slide's photos were taken, or from which to which. */
  dates(locale: string | undefined) {
    const times = this.assets.map(({ localDateTime }) => Date.parse(localDateTime));
    const [first, last] = [Math.min(...times), Math.max(...times)].map((time) =>
      DateTime.fromMillis(time, { zone: 'utc' }),
    );
    return first.hasSame(last, 'day')
      ? first.toLocaleString(DateTime.DATE_FULL, { locale })
      : Interval.fromDateTimes(first, last).toLocaleString(DateTime.DATE_FULL, { locale });
  }

  /** Takes one photo of a collage out of the memory. The others stay on screen. */
  async remove(id: string) {
    const current = this.#current();
    const asset = this.assets.find((one) => one.id === id);
    const other = this.assets.find((one) => one.id !== id);
    if (current && asset && other) {
      const nextHref = current.getAssetHref(other.id);
      await memoryManager.deleteCurrentAsset({ ...current, asset: toTimelineAsset(asset), nextHref });
    }
  }

  #assetsOf(index: number) {
    const page = this.#pages[index];
    return page ? this.#assets.slice(page.start, page.start + page.count) : [];
  }
}
