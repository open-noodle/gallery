<script lang="ts">
  import { NEUTRAL_IMAGE_ADJUST } from '#lib/gallery/edit/image-adjust.ts';
  import { drawPortrait, type Aim, type PortraitWork } from '#lib/gallery/edit/portrait.ts';
  import { PortraitLight } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  /** A small picture of the photo in one of the lights. */
  type Props = {
    light: PortraitLight;
    sample: ImageData;
    work: PortraitWork;
    aim: Aim;
    isSelected: boolean;
    onclick: () => void;
  };
  let { light, sample, work, aim, isSelected, onclick }: Props = $props();

  let canvas = $state<HTMLCanvasElement>();

  $effect(() => {
    if (!canvas) {
      return;
    }
    const { width, height, data } = sample;
    const pixels = new ImageData(new Uint8ClampedArray(data), width, height);
    drawPortrait(pixels.data, width, work, { ...NEUTRAL_IMAGE_ADJUST, ...aim, light, lightStrength: 100 });
    canvas.width = width;
    canvas.height = height;
    canvas.getContext('2d')!.putImageData(pixels, 0, 0);
  });
</script>

<button type="button" class="flex min-w-0 flex-col items-center gap-1.5 text-xs" aria-pressed={isSelected} {onclick}>
  <canvas
    bind:this={canvas}
    class={['aspect-square w-full rounded-xl object-cover', isSelected && 'ring-3 ring-primary']}
    aria-hidden="true"
  ></canvas>
  <span class={['w-full truncate', isSelected && 'font-medium text-primary']}>{$t(`editor_portrait_${light}`)}</span>
</button>
