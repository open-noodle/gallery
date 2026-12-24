<script lang="ts">
  import { NEUTRAL_IMAGE_ADJUST, adjustPixels } from '#lib/gallery/edit/image-adjust.ts';
  import { lookAdjust, type LookId } from '#lib/gallery/edit/looks.ts';
  import { t } from 'svelte-i18n';

  /** A small picture of the photo with a look; without `look` it is the photo as it was taken. */
  type Props = {
    look?: LookId;
    sample: ImageData | null;
    invert: boolean;
    isSelected: boolean;
    onclick: () => void;
  };
  let { look, sample, invert, isSelected, onclick }: Props = $props();

  let canvas = $state<HTMLCanvasElement>();
  const label = $derived(look ? $t(`editor_look_${look}`) : $t('editor_look_original'));

  $effect(() => {
    if (!sample || !canvas) {
      return;
    }
    const { width, height, data } = sample;
    const pixels = new ImageData(new Uint8ClampedArray(data), width, height);
    adjustPixels(pixels.data, width, look ? lookAdjust(look, 100, invert) : { ...NEUTRAL_IMAGE_ADJUST, invert });
    canvas.width = width;
    canvas.height = height;
    canvas.getContext('2d')!.putImageData(pixels, 0, 0);
  });
</script>

<button type="button" class="group flex flex-col gap-1 text-center text-xs" aria-pressed={isSelected} {onclick}>
  <canvas
    bind:this={canvas}
    class={[
      'aspect-square w-full rounded-xl bg-gray-200 object-cover ring-offset-2 ring-offset-white transition-shadow dark:bg-white/10 dark:ring-offset-black',
      isSelected
        ? 'ring-2 ring-primary'
        : 'group-hover:ring-1 group-hover:ring-gray-500 dark:group-hover:ring-white/60',
    ]}
    aria-hidden="true"
  ></canvas>
  <span class={isSelected ? 'font-medium text-primary' : ''}>{label}</span>
</button>
