<script lang="ts">
  import PortraitTap from '#lib/gallery/edit/PortraitTap.svelte';
  import { bend } from '#lib/gallery/edit/bend.ts';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { adjustPixels } from '#lib/gallery/edit/image-adjust.ts';
  import { bendsOf } from '#lib/gallery/edit/lens.ts';
  import { loupesOf, magnify } from '#lib/gallery/edit/magnify.ts';
  import { currentView } from '#lib/gallery/edit/markup-drawing.ts';
  import { isLens, isMagnifier } from '#lib/gallery/edit/markup.ts';
  import { portraitTools } from '#lib/gallery/edit/portrait-tools.svelte.ts';
  import {
    PORTRAIT_KEYS,
    drawPortrait,
    hasPortrait,
    preparePortrait,
    type PortraitWork,
  } from '#lib/gallery/edit/portrait.ts';
  import { straightenZoom } from '#lib/gallery/edit/straighten.ts';
  import { CHANNELS } from '#lib/gallery/edit/tones.ts';
  import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
  import type { MarkupLensBend } from '@immich/sdk';
  import { onDestroy } from 'svelte';

  /**
  Draws the photo with the values no CSS filter can show, over the editor's own image. The size keeps a slider smooth:
  the saved photo is drawn by the server at full size, with the same arithmetic.
  */
  type Props = { src: string; transform: string };
  let { src, transform }: Props = $props();

  const LONG_EDGE = 1280;
  const DRAFT_EDGE = 420;
  /** Milliseconds without a change after which a blur is drawn at full size. */
  const SETTLED = 150;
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

  onDestroy(() => portraitTools.reset());

  // A saved blur is drawn as soon as the editor opens, before anyone looks at the Portrait tab.
  $effect(() => {
    if (imageAdjustManager.hasPortrait && portraitTools.status === 'idle') {
      void portraitTools.open();
    }
  });

  type Drawing = {
    /** The photo turned straight, with what the blur is worked out from: only turning it more makes these again. */
    turned?: { of: ImageData; degrees: number; photo: ImageData; work?: PortraitWork };
    /** The last blur and light: changing a color does not draw them again. */
    portrait?: { of: PortraitWork; key: string; data: Uint8ClampedArray };
  };
  const full: Drawing = {};
  /** A blur takes too long to follow a slider at full size, so it does that smaller. */
  const draft: Drawing = {};

  const turn = (drawing: Drawing, untouched: ImageData, image: HTMLImageElement, degrees: number) => {
    if (drawing.turned?.of !== untouched || drawing.turned.degrees !== degrees) {
      const photo =
        drawing === full && degrees === 0 ? untouched : read(image, drawing === full ? LONG_EDGE : DRAFT_EDGE, degrees);
      drawing.turned = { of: untouched, degrees, photo };
    }
    return drawing.turned;
  };

  const drawDepth = (target: HTMLCanvasElement, { width, height, near }: PortraitWork) => {
    const pixels = new ImageData(width, height);
    for (const [i, value] of near.entries()) {
      pixels.data.set([value * 255, value * 255, value * 255, 255], i * 4);
    }
    target.width = width;
    target.height = height;
    target.getContext('2d')!.putImageData(pixels, 0, 0);
  };

  /** As text, so that drawing anything else does not draw the photo again. */
  const magnifierPoints = $derived(
    JSON.stringify(imageAdjustManager.marks.filter((mark) => isMagnifier(mark)).map(({ points }) => ({ points }))),
  );

  const lensBends = $derived(
    JSON.stringify(
      imageAdjustManager.marks.filter((mark) => isLens(mark)).flatMap((mark) => bendsOf(mark, currentView(0))),
    ),
  );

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
    const { depth } = portraitTools;
    const { isShowingDepth } = imageAdjustManager;
    const magnifiers = JSON.parse(magnifierPoints) as { points: number[] }[];
    const bends = JSON.parse(lensBends) as MarkupLensBend[];

    const draw = (drawing: Drawing) => {
      // Turned before the colors, as on the server, so that a vignette stays with the crop.
      const current = turn(drawing, untouched, image, adjust.straighten);
      const { width, height } = current.photo;
      let { data } = current.photo;
      if (depth && (isShowingDepth || hasPortrait(adjust))) {
        current.work ??= preparePortrait(current.photo, depth, adjust.straighten);
        if (isShowingDepth) {
          drawDepth(target, current.work);
          return;
        }
        const key = PORTRAIT_KEYS.map((name) => adjust[name]).join(',');
        if (drawing.portrait?.of !== current.work || drawing.portrait.key !== key) {
          drawing.portrait = { of: current.work, key, data: new Uint8ClampedArray(data) };
          drawPortrait(drawing.portrait.data, width, current.work, adjust);
        }
        data = drawing.portrait.data as typeof data;
      }
      const pixels = new ImageData(new Uint8ClampedArray(data), width, height);
      adjustPixels(pixels.data, width, adjust, region);
      bend(pixels.data, width, bends, adjust.straighten);
      magnify(pixels.data, width, loupesOf(magnifiers, { width, height }), adjust.straighten);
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
    };

    const blurs = full.turned?.degrees === adjust.straighten ? full.turned.work?.blurs : undefined;
    const isNewBlur = blurs?.blur !== adjust.blur / 100 || blurs.focus !== adjust.focus / 100;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const frame = requestAnimationFrame(() => {
      if (!depth || isShowingDepth || adjust.blur === 0 || !isNewBlur) {
        draw(full);
        return;
      }
      draw(draft);
      timer = setTimeout(() => draw(full), SETTLED);
    });
    return () => {
      cancelAnimationFrame(frame);
      clearTimeout(timer);
    };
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
{#if imageAdjustManager.mode === 'portrait' && portraitTools.depth}
  <PortraitTap />
{/if}
