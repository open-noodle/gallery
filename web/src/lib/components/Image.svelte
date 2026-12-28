<script lang="ts">
  import { ImageRetry } from '#lib/gallery/image-retry/image-retry.svelte.ts';
  import { isFirefox } from '#lib/utils/asset-utils.ts';
  import { cancelImageUrl } from '#lib/utils/sw-messaging.ts';
  import { onDestroy, untrack } from 'svelte';
  import type { HTMLImgAttributes } from 'svelte/elements';

  type Props = Omit<HTMLImgAttributes, 'onload' | 'onerror'> & {
    src: string | undefined;
    onStart?: () => void;
    onLoad?: () => void;
    onError?: (error: Error) => void;
    ref?: HTMLImageElement;
    /** gallery-fork: ask again when the image fails, before calling onError */
    autoRetry?: boolean;
  };

  let {
    src,
    onStart,
    onLoad,
    onError,
    ref = $bindable(),
    autoRetry = false,
    crossorigin = 'anonymous',
    ...rest
  }: Props = $props();

  let capturedSource: string | undefined = $state();
  let loaded = $state(false);
  let destroyed = false;
  const retry = new ImageRetry();

  $effect(() => {
    // gallery-fork: re-capture whenever the source CHANGES (not only on first
    // capture) and release the previous object URL, in upstream's early-return shape.
    if (src === undefined || src === capturedSource) {
      return;
    }

    const oldSource = capturedSource;
    capturedSource = src;
    untrack(() => {
      if (oldSource !== undefined) {
        cancelImageUrl(oldSource);
        retry.reset();
      }
      onStart?.();
    });
  });

  onDestroy(() => {
    destroyed = true;
    retry.reset();
    if (capturedSource !== undefined) {
      cancelImageUrl(capturedSource);
    }
  });

  const completeLoad = () => {
    if (destroyed) {
      return;
    }
    loaded = true;
    onLoad?.();
  };

  const handleLoad = () => {
    if (destroyed || !src) {
      return;
    }

    if (isFirefox && ref) {
      ref.decode().then(completeLoad).catch(completeLoad);
      return;
    }

    completeLoad();
  };

  const handleError = () => {
    if (destroyed || !src) {
      return;
    }
    if (autoRetry && retry.schedule()) {
      return;
    }
    onError?.(new Error(`Failed to load image: ${src}`));
  };
</script>

{#if capturedSource}
  {#key `${retry.attempt}:${capturedSource}`}
    <img
      bind:this={ref}
      src={capturedSource}
      {crossorigin}
      {...rest}
      style:visibility={isFirefox && !loaded ? 'hidden' : undefined}
      onload={handleLoad}
      onerror={handleError}
    />
  {/key}
{/if}
