import { collagePages, collageStay, pageOf, type CollagePhoto } from '#lib/gallery/memory-collage/collage.ts';
import { pickMusic } from '#lib/gallery/memory-collage/memory-music.ts';
import type { RecapMusic } from '#lib/gallery/recap/recap-music.ts';
import { AssetTypeEnum, type AssetResponseDto, type MemoryResponseDto } from '@immich/sdk';

const toCollagePhoto = ({ width, height, type, localDateTime }: AssetResponseDto): CollagePhoto => ({
  width,
  height,
  isVideo: type === AssetTypeEnum.Video,
  at: Date.parse(localDateTime),
});

const textOf = (value: unknown) => (typeof value === 'string' ? value : undefined);

/** The pages of the memory that is open, around its current photo. */
export class MemoryPages {
  #memory: () => MemoryResponseDto | undefined;
  #photo: () => number;

  music?: RecapMusic;

  readonly #photos = $derived.by(() => (this.#memory()?.assets ?? []).map((asset) => toCollagePhoto(asset)));
  readonly #pages = $derived(collagePages(this.#photos));
  readonly page = $derived.by(() => this.#pages[pageOf(this.#pages, this.#photo())]);
  /** The same while a page fills. */
  readonly key = $derived.by(() => `${this.#memory()?.id}-${this.page?.start}`);
  readonly assets = $derived.by(() =>
    this.page ? (this.#memory()?.assets ?? []).slice(this.page.start, this.page.start + this.page.count) : [],
  );
  readonly photos = $derived(this.page ? this.#photos.slice(this.page.start, this.page.start + this.page.count) : []);
  /** Which photo of the page is the current one: those after it are not there yet. */
  readonly at = $derived.by(() => this.#photo() - (this.page?.start ?? 0));
  /** The loop that suits this memory. */
  readonly track = $derived.by(() => {
    const memory = this.#memory();
    if (!memory) {
      return;
    }
    const data = memory.data as { ruleId?: unknown; context?: { theme?: unknown } };
    return pickMusic({
      type: memory.type,
      rule: textOf(data.ruleId),
      theme: textOf(data.context?.theme),
      photos: memory.assets.map((asset) => ({
        isVideo: asset.type === AssetTypeEnum.Video,
        at: Date.parse(asset.localDateTime),
        thumbhash: asset.thumbhash,
      })),
      now: Date.now(),
    });
  });

  constructor(memory: () => MemoryResponseDto | undefined, photo: () => number) {
    this.#memory = memory;
    this.#photo = photo;
  }

  /** How many seconds the current photo stays when one on its own stays `wanted`. With a loop it ends on the beat. */
  stay(wanted: number) {
    const seconds = wanted * collageStay(this.#pages, this.#photo());
    return Math.max(1, this.music?.pageSeconds(seconds) ?? seconds);
  }
}
