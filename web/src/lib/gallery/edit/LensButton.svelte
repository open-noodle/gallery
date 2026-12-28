<script lang="ts">
  import { bend } from '#lib/gallery/edit/bend.ts';
  import { bendsOf, type LensId } from '#lib/gallery/edit/lens.ts';
  import { hasLensArt, loadLensArt } from '#lib/gallery/edit/mark-pictures.ts';
  import { drawMarks, type View } from '#lib/gallery/edit/markup.ts';
  import { MarkupKind, type MarkupMark } from '@immich/sdk';
  import { LoadingSpinner } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /** A small picture of a face with a lens on it; without `lens` it is the face alone. */
  type Props = {
    lens?: LensId;
    /** The untouched photo, if its pixels can be read. */
    sample: ImageData | null;
    eyes?: number[];
    text?: string;
    isSelected: boolean;
    isWaiting?: boolean;
    disabled?: boolean;
    onclick: () => void;
  };
  let { lens, sample, eyes, text, isSelected, isWaiting = false, disabled = false, onclick }: Props = $props();

  const SIZE = 132;
  /** How many times the distance between the eyes is shown, and how far down they are: hats need the room. */
  const [REACH, EYES_AT] = [4.8, 0.56];

  let canvas = $state<HTMLCanvasElement>();
  let isLoaded = $state(hasLensArt());
  const label = $derived(lens ? $t(`editor_lens_${lens}`) : $t('none'));

  $effect(() => {
    void loadLensArt()
      .then(() => (isLoaded = true))
      .catch((error: unknown) => console.error('Failed to load the lenses', error));
  });

  /** The eyes on the picture, over the face if there is one. */
  const drawFace = (context: CanvasRenderingContext2D): number[] => {
    if (!sample || !eyes) {
      const half = 0.5 / REACH;
      return [0.5 - half, EYES_AT, 0.5 + half, EYES_AT];
    }
    const { width, height } = sample;
    const [x0, y0, x1, y1] = eyes.map((value, i) => value * (i % 2 === 0 ? width : height));
    const part = Math.min(Math.hypot(x1 - x0, y1 - y0) * REACH, width, height);
    const within = (value: number, end: number) => Math.min(Math.max(value, 0), end - part);
    const [left, top] = [within((x0 + x1 - part) / 2, width), within((y0 + y1) / 2 - part * EYES_AT, height)];
    const photo = new OffscreenCanvas(width, height);
    photo.getContext('2d')!.putImageData(sample, 0, 0);
    context.drawImage(photo, left, top, part, part, 0, 0, SIZE, SIZE);
    return [(x0 - left) / part, (y0 - top) / part, (x1 - left) / part, (y1 - top) / part];
  };
  const draw = (context: CanvasRenderingContext2D) => {
    context.clearRect(0, 0, SIZE, SIZE);
    const points = drawFace(context);
    if (!lens) {
      return;
    }
    const mark: MarkupMark = { kind: MarkupKind.Lens, lens, color: '#ffffff', width: 1, opacity: 100, points, text };
    const view: View = {
      width: SIZE,
      height: SIZE,
      degrees: 0,
      mirrorHorizontal: false,
      mirrorVertical: false,
      rotation: 0,
    };
    if (sample && eyes) {
      const pixels = context.getImageData(0, 0, SIZE, SIZE);
      bend(pixels.data, SIZE, bendsOf(mark, view), 0);
      context.putImageData(pixels, 0, 0);
      drawMarks(context, [mark], view, 'highlight');
    }
    drawMarks(context, [mark], view, 'ink');
  };

  $effect(() => {
    if (canvas && isLoaded) {
      draw(canvas.getContext('2d', { willReadFrequently: true })!);
    }
  });
</script>

<button
  type="button"
  class="group flex min-w-0 flex-col gap-1 text-center text-xs disabled:opacity-40"
  aria-pressed={isSelected}
  aria-busy={isWaiting}
  {disabled}
  {onclick}
>
  <span
    class={[
      'relative block aspect-square w-full overflow-hidden rounded-xl bg-gray-300 ring-offset-2 ring-offset-white transition-shadow dark:bg-white/15 dark:ring-offset-black',
      isSelected
        ? 'ring-2 ring-primary'
        : 'group-hover:ring-gray-500 group-enabled:group-hover:ring-1 dark:group-hover:ring-white/60',
    ]}
  >
    <canvas bind:this={canvas} width={SIZE} height={SIZE} class="size-full" aria-hidden="true"></canvas>
    {#if isWaiting}
      <span class="absolute inset-0 flex items-center justify-center bg-black/40"><LoadingSpinner /></span>
    {/if}
  </span>
  <span class={['line-clamp-2', isSelected && 'font-medium text-primary']}>{label}</span>
</button>
