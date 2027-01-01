<script lang="ts">
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { appFont, loadMarkupFonts } from '#lib/gallery/edit/markup-drawing.ts';
  import { markupTools } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import { boxOf, drawMarks, isHighlight, unitOf, type Layer } from '#lib/gallery/edit/markup.ts';
  import { transformManager } from '#lib/managers/edit/transform-manager.svelte.ts';
  import { MarkupKind } from '@immich/sdk';
  import { onDestroy, untrack } from 'svelte';
  import { t } from 'svelte-i18n';

  /** Shows what is drawn over the photo in the editor, and takes the drawing in the Markup tab. */
  let highlight = $state<HTMLCanvasElement>();
  let ink = $state<HTMLCanvasElement>();
  let pad = $state<HTMLElement>();
  /** Counts the fonts that arrived, to draw again. */
  let fontsLoaded = $state(0);

  /** How near a drawing has to be touched, in pixels. */
  const SLACK = { mouse: 8, touch: 16 };
  const HANDLE = 22;
  const KEYS: Record<string, [number, number]> = {
    ArrowLeft: [-1, 0],
    ArrowRight: [1, 0],
    ArrowUp: [0, -1],
    ArrowDown: [0, 1],
  };

  const { view } = $derived(markupTools);
  const isActive = $derived(imageAdjustManager.mode === 'markup');
  const isShown = $derived(!imageAdjustManager.isComparing && !imageAdjustManager.isShowingDepth);
  const hasHighlight = $derived(imageAdjustManager.marks.some((mark) => isHighlight(mark)));
  const box = $derived.by(() => {
    void fontsLoaded;
    const { selected } = markupTools;
    if (!isActive || !selected) {
      return;
    }
    const { x, y, width, height } = boxOf(selected, view, appFont());
    const line = selected.kind === MarkupKind.Text ? 0 : selected.width * unitOf(view);
    return { x: x - line / 2, y: y - line / 2, width: width + line, height: height + line };
  });

  const fonts = $derived([...new Set(imageAdjustManager.marks.map(({ font }) => font))].join(','));
  $effect(() => {
    if (fonts) {
      void loadMarkupFonts(imageAdjustManager.marks).then(() => fontsLoaded++);
    }
  });

  const draw = (canvas: HTMLCanvasElement | undefined, layer: Layer) => {
    if (!canvas || !(view.width > 0 && view.height > 0)) {
      return;
    }
    const scale = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.round(view.width * scale);
    canvas.height = Math.round(view.height * scale);
    const context = canvas.getContext('2d')!;
    context.scale(canvas.width / view.width, canvas.height / view.height);
    drawMarks(context, isShown ? imageAdjustManager.marks : [], view, layer, appFont());
  };
  $effect(() => {
    void fontsLoaded;
    if (hasHighlight) {
      draw(highlight, 'highlight');
    }
    draw(ink, 'ink');
  });

  // The keys are for what was just added too, before anyone clicks it. A text has a field of its own.
  $effect(() => {
    if (
      isActive &&
      imageAdjustManager.selectedMark !== -1 &&
      untrack(() => markupTools.selected?.kind) !== MarkupKind.Text
    ) {
      pad?.focus({ preventScroll: true });
    }
  });

  let isPressed = false;
  const at = (event: PointerEvent) => {
    const { mouseX, mouseY } = transformManager.getMousePosition(event);
    return [mouseX, mouseY, event.pointerType === 'touch' ? SLACK.touch : SLACK.mouse] as const;
  };
  const press = (event: PointerEvent & { currentTarget: HTMLElement }) => {
    if (!event.isPrimary) {
      isPressed = false;
      markupTools.cancel();
      return;
    }
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    event.currentTarget.setPointerCapture(event.pointerId);
    pad?.focus({ preventScroll: true });
    isPressed = true;
    const [x, y, slack] = at(event);
    const reach = HANDLE + (event.pointerType === 'touch' ? 6 : 0) - 10;
    const handle = markupTools.handles.find((each) => Math.hypot(each.x - x, each.y - y) < reach);
    markupTools.press(x, y, slack, handle?.index);
  };
  const move = (event: PointerEvent) => {
    if (isPressed && event.isPrimary) {
      // Every place a fast pen was at, not only the last one before the screen was drawn.
      // eslint-disable-next-line tscompat/tscompat -- a browser without it draws the last place only
      const events = event.getCoalescedEvents?.() ?? [];
      for (const each of events.length > 0 ? events : [event]) {
        markupTools.drag(...at(each));
      }
    }
  };
  const release = (event: PointerEvent) => {
    if (isPressed && event.isPrimary) {
      isPressed = false;
      if (event.type === 'pointerup') {
        markupTools.release();
      } else {
        markupTools.cancel();
      }
    }
  };
  const onkeydown = (event: KeyboardEvent) => {
    if (!markupTools.selected || event.ctrlKey || event.metaKey || event.altKey) {
      return;
    }
    const step = KEYS[event.key];
    if (step) {
      const distance = event.shiftKey ? 10 : 2;
      markupTools.nudge(step[0] * distance, step[1] * distance);
    } else if (event.key === 'Delete' || event.key === 'Backspace') {
      markupTools.removeSelected();
    } else {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
  };

  onDestroy(() => markupTools.reset());
</script>

<canvas
  bind:this={highlight}
  class={['pointer-events-none absolute inset-0 size-full mix-blend-multiply', !hasHighlight && 'invisible']}
  aria-hidden="true"
  data-testid="markup-highlight"
></canvas>
<canvas
  bind:this={ink}
  class="pointer-events-none absolute inset-0 size-full"
  aria-hidden="true"
  data-testid="markup-ink"
></canvas>
{#if isActive}
  <!-- svelte-ignore a11y_no_noninteractive_tabindex, a11y_no_noninteractive_element_interactions -->
  <div
    bind:this={pad}
    class={[
      'absolute inset-0 touch-none outline-none',
      markupTools.tool === 'select' ? 'cursor-default' : 'cursor-crosshair',
    ]}
    role="group"
    tabindex="0"
    aria-label={$t('editor_markup_canvas')}
    onpointerdown={press}
    onpointermove={move}
    onpointerup={release}
    onpointercancel={release}
    {onkeydown}
    data-testid="markup-pad"
  >
    {#if box}
      <div
        class="pointer-events-none absolute rounded-sm outline-2 outline-offset-6 outline-white/90 outline-dashed"
        style:left="{box.x}px"
        style:top="{box.y}px"
        style:width="{box.width}px"
        style:height="{box.height}px"
        style:filter="drop-shadow(0 0 1px black)"
        data-testid="markup-selection"
      ></div>
      {#each markupTools.handles as { index, x, y } (index)}
        <div
          class="absolute size-4 -translate-1/2 cursor-move rounded-full border-2 border-white bg-primary shadow-sm"
          style:left="{x}px"
          style:top="{y}px"
          data-testid="markup-handle"
        ></div>
      {/each}
    {/if}
  </div>
{/if}
