<script lang="ts">
  import { cropTools } from '#lib/gallery/edit/crop-tools.svelte.ts';
  import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';

  /** Lies over the photo while a crop is drawn, for a mouse, a pen or a finger. */
  let start: ReturnType<typeof transformManager.getMousePosition> | undefined;

  const begin = (event: PointerEvent & { currentTarget: HTMLElement }) => {
    if (event.button !== 0 || !event.isPrimary) {
      return;
    }
    event.currentTarget.setPointerCapture(event.pointerId);
    start = transformManager.getMousePosition(event);
    transformManager.isInteracting = true;
  };
  const move = (event: PointerEvent) => {
    if (start && event.isPrimary) {
      cropTools.drawBox(start, transformManager.getMousePosition(event));
    }
  };
  const end = (event: PointerEvent) => {
    if (!start || !event.isPrimary) {
      return;
    }
    const isBox = event.type === 'pointerup' && cropTools.drawBox(start, transformManager.getMousePosition(event));
    start = undefined;
    transformManager.isInteracting = false;
    if (isBox) {
      cropTools.isDrawing = false;
    }
  };
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="absolute inset-0 cursor-crosshair touch-none"
  onpointerdown={begin}
  onpointermove={move}
  onpointerup={end}
  onpointercancel={end}
  data-testid="crop-draw"
></div>
