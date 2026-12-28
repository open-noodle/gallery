<script lang="ts">
  import type { MarkupTools } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import {
    SIZED,
    appFont,
    boxOf,
    drawMarks,
    isHighlight,
    loadMarkAssets,
    unitOf,
    type Layer,
  } from '#lib/gallery/edit/markup.ts';
  import { MarkupKind } from '@immich/sdk';
  import { onDestroy } from 'svelte';
  import { t } from 'svelte-i18n';

  /** Shows what is drawn over a photo or a collage, and takes the drawing while it is active. */
  type Props = { tools: MarkupTools; isActive: boolean; isShown?: boolean };
  let { tools, isActive, isShown = true }: Props = $props();

  let highlight = $state<HTMLCanvasElement>();
  let ink = $state<HTMLCanvasElement>();
  let pad = $state<HTMLElement>();
  /** Counts the fonts and pictures that arrived, to draw again. */
  let assetsLoaded = $state(0);

  /** How near a drawing has to be touched, in pixels. */
  const SLACK = { mouse: 8, touch: 16 };
  const HANDLE = 22;
  const KEYS: Record<string, [number, number]> = {
    ArrowLeft: [-1, 0],
    ArrowRight: [1, 0],
    ArrowUp: [0, -1],
    ArrowDown: [0, 1],
  };

  const { view } = $derived(tools);
  const { marks } = $derived(tools.target);
  const hasHighlight = $derived(marks.some((mark) => isHighlight(mark)));
  const box = $derived.by(() => {
    void assetsLoaded;
    const { selected } = tools;
    if (!isActive || !selected) {
      return;
    }
    const { x, y, width, height } = boxOf(selected, view, appFont());
    const line = SIZED.has(selected.kind) || selected.kind === MarkupKind.Lens ? 0 : selected.width * unitOf(view);
    return { x: x - line / 2, y: y - line / 2, width: width + line, height: height + line };
  });

  const assets = $derived([...new Set(marks.flatMap(({ font, picture, kind }) => [font, picture, kind]))].join(','));
  $effect(() => {
    if (assets) {
      loadMarkAssets(marks)
        .then(() => assetsLoaded++)
        // Saving loads them again, and stops when that fails.
        .catch((error: unknown) => console.error('Failed to load what is drawn on the photo', error));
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
    drawMarks(context, isShown ? marks : [], view, layer, appFont());
  };
  $effect(() => {
    void assetsLoaded;
    if (hasHighlight) {
      draw(highlight, 'highlight');
    }
    draw(ink, 'ink');
  });

  let isPressed = false;
  const at = (event: PointerEvent) => {
    const rect = pad!.getBoundingClientRect();
    const [x, y] = tools.target.positionOf?.(event) ?? [event.clientX - rect.left, event.clientY - rect.top];
    return [x, y, event.pointerType === 'touch' ? SLACK.touch : SLACK.mouse] as const;
  };
  const press = (event: PointerEvent & { currentTarget: HTMLElement }) => {
    if (!event.isPrimary) {
      isPressed = false;
      tools.cancel();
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
    const handle = tools.handles.find((each) => Math.hypot(each.x - x, each.y - y) < reach);
    tools.press(x, y, slack, handle?.index);
  };
  const move = (event: PointerEvent) => {
    if (isPressed && event.isPrimary) {
      // Every place a fast pen was at, not only the last one before the screen was drawn.
      // eslint-disable-next-line tscompat/tscompat -- a browser without it draws the last place only
      const events = event.getCoalescedEvents?.() ?? [];
      for (const each of events.length > 0 ? events : [event]) {
        tools.drag(...at(each));
      }
    }
  };
  const release = (event: PointerEvent) => {
    if (isPressed && event.isPrimary) {
      isPressed = false;
      if (event.type === 'pointerup') {
        tools.release();
      } else {
        tools.cancel();
      }
    }
  };
  const onkeydown = (event: KeyboardEvent) => {
    if (!tools.selected || event.ctrlKey || event.metaKey || event.altKey) {
      return;
    }
    const step = KEYS[event.key];
    if (step) {
      const distance = event.shiftKey ? 10 : 2;
      tools.nudge(step[0] * distance, step[1] * distance);
    } else if (event.key === 'Delete' || event.key === 'Backspace') {
      tools.removeSelected();
    } else {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
  };

  onDestroy(() => tools.reset());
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
      tools.tool === 'select' ? 'cursor-default' : 'cursor-crosshair',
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
      {#each tools.handles as { index, x, y } (index)}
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
