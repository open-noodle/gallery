<script lang="ts">
  import { canTurnGuide, guidePath } from '#lib/gallery/edit/crop-guides.ts';
  import { cropTools } from '#lib/gallery/edit/crop-tools.svelte.ts';
  import { editorCropGuide } from '#lib/gallery/stores/preferences.store.ts';

  /** The guide lines over the crop. Thirds are Immich's own, which show while the crop is moved. */
  let width = $state(0);
  let height = $state(0);

  const shown = $derived.by(() => {
    const { guide } = $editorCropGuide;
    const isImmichs = guide === 'thirds' || guide === 'none';
    return isImmichs ? (cropTools.isTurning ? 'squares' : 'none') : guide;
  });
  const path = $derived(guidePath(shown, width, height));
  const turn = $derived(canTurnGuide(shown) ? $editorCropGuide.turn : 0);
</script>

<div class="pointer-events-none absolute inset-0" bind:clientWidth={width} bind:clientHeight={height}>
  {#if path}
    <svg
      viewBox="0 0 {width} {height}"
      class="size-full"
      style:transform="scale({turn % 2 === 0 ? 1 : -1}, {turn < 2 ? 1 : -1})"
      fill="none"
      aria-hidden="true"
      data-testid="crop-guide"
      data-guide={shown}
    >
      <path d={path} stroke="#0006" stroke-width="2.6" />
      <path d={path} stroke="#fffb" stroke-width="1.1" />
    </svg>
  {/if}
</div>
