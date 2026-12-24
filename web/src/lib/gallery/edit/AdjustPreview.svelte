<script lang="ts">
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { adjustPixels } from '#lib/gallery/edit/image-adjust.ts';
  import { straightenZoom } from '#lib/gallery/edit/straighten.ts';
  import { CHANNELS } from '#lib/gallery/edit/tones.ts';
  import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';

  /**
  Draws the photo with the values no CSS filter can show, over the editor's own image. The size keeps a slider smooth:
  the saved photo is drawn by the server at full size, with the same arithmetic.
  */
  type Props = { src: string; transform: string };
  let { src, transform }: Props = $props();

  const LONG_EDGE = 1280;
  const SAMPLE_EDGE = 200;
  const LEVEL_EDGE = 320;

  let canvas = $state<HTMLCanvasElement>();
  let source = $state.raw<ImageData | null>(null);
  let loaded = $state.raw<HTMLImageElement | null>(null);

  const read = (image: HTMLImageElement, longEdge: number, degrees = 0) => {
    const scale = Math.min(longEdge / Math.max(image.naturalWidth, image.naturalHeight), 1);
    const width = Math.max(Math.round(image.naturalWidth * scale), 1);
    const height = Math.max(Math.round(image.naturalHeight * scale), 1);
    const context = new OffscreenCanvas(width, height).getContext('2d', { willReadFrequently: true })!;
    if (degrees !== 0) {
      const zoom = straightenZoom({ width, height }, degrees);
      context.translate(width / 2, height / 2);
      context.rotate((degrees * Math.PI) / 180);
      context.scale(zoom, zoom);
      context.translate(-width / 2, -height / 2);
    }
    context.drawImage(image, 0, 0, width, height);
    return context.getImageData(0, 0, width, height);
  };

  $effect(() => {
    let isCurrent = true;
    const image = new Image();
    image.crossOrigin = 'anonymous';
    image.addEventListener('load', () => {
      if (!isCurrent) {
        return;
      }
      loaded = image;
      source = read(image, LONG_EDGE);
      imageAdjustManager.sample = read(image, SAMPLE_EDGE);
      imageAdjustManager.levelSample = read(image, LEVEL_EDGE);
      imageAdjustManager.hasPixels = true;
    });
    image.addEventListener('error', () => {
      if (isCurrent) {
        imageAdjustManager.isPixelsBlocked = true;
      }
    });
    image.src = src;
    return () => {
      isCurrent = false;
    };
  });

  /** The crop as fractions of the photo before it is mirrored: the vignette belongs to what is kept. */
  const cropRegion = () => {
    const { width, height } = transformManager.previewImageSize;
    const { region, mirrorHorizontal, mirrorVertical } = transformManager;
    if (!(width > 0 && height > 0 && region.width > 0 && region.height > 0)) {
      return;
    }
    const part = {
      x: region.x / width,
      y: region.y / height,
      width: region.width / width,
      height: region.height / height,
    };
    return {
      ...part,
      x: mirrorHorizontal ? 1 - part.x - part.width : part.x,
      y: mirrorVertical ? 1 - part.y - part.height : part.y,
    };
  };

  $effect(() => {
    if (!source || !loaded || !canvas || !imageAdjustManager.isDrawn) {
      return;
    }
    const target = canvas;
    const [untouched, image] = [source, loaded];
    const adjust = { ...imageAdjustManager.current };
    const hidden = CHANNELS.flatMap((channel, index) => (imageAdjustManager.channels[channel] ? [] : index));
    const region = adjust.vignette === 0 ? undefined : cropRegion();

    const frame = requestAnimationFrame(() => {
      // Turned before the colors, as on the server, so that a vignette stays with the crop.
      const { width, height, data } = adjust.straighten === 0 ? untouched : read(image, LONG_EDGE, adjust.straighten);
      const pixels = new ImageData(new Uint8ClampedArray(data), width, height);
      adjustPixels(pixels.data, width, adjust, region);
      for (const channel of hidden) {
        for (let i = channel; i < pixels.data.length; i += 4) {
          pixels.data[i] = 0;
        }
      }
      if (target.width !== width || target.height !== height) {
        target.width = width;
        target.height = height;
      }
      target.getContext('2d')!.putImageData(pixels, 0, 0);
    });
    return () => cancelAnimationFrame(frame);
  });
</script>

<canvas
  bind:this={canvas}
  class={[
    'pointer-events-none absolute inset-0 size-full transition-transform motion-reduce:transition-none',
    !imageAdjustManager.isDrawn && 'invisible',
  ]}
  style:transform
  aria-hidden="true"
  data-testid="adjust-preview"
></canvas>
