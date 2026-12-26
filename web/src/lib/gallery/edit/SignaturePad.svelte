<script lang="ts">
  import type { MarkupTools } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import { Button, HStack } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /** Signing with a finger, a pen or a mouse. The signature stays on this device. */
  let { tools }: { tools: MarkupTools } = $props();

  const WIDTH = 900;
  const HEIGHT = 360;

  let canvas = $state<HTMLCanvasElement>();
  let strokes = $state.raw<[number, number][][]>([]);
  const isSigned = $derived(strokes.some((stroke) => stroke.length > 1));

  $effect(() => {
    const context = canvas?.getContext('2d');
    if (!context) {
      return;
    }
    context.clearRect(0, 0, WIDTH, HEIGHT);
    context.lineWidth = 7;
    context.lineCap = 'round';
    context.lineJoin = 'round';
    for (const stroke of strokes) {
      context.beginPath();
      for (const [x, y] of stroke) {
        context.lineTo(x, y);
      }
      context.stroke();
    }
  });

  const at = (event: PointerEvent): [number, number] => {
    const rect = canvas!.getBoundingClientRect();
    return [((event.clientX - rect.left) / rect.width) * WIDTH, ((event.clientY - rect.top) / rect.height) * HEIGHT];
  };
  const press = (event: PointerEvent) => {
    if (event.button === 0 && event.isPrimary) {
      event.preventDefault();
      canvas!.setPointerCapture(event.pointerId);
      strokes = [...strokes, [at(event)]];
    }
  };
  const move = (event: PointerEvent) => {
    if (event.isPrimary && canvas!.hasPointerCapture(event.pointerId)) {
      strokes = [...strokes.slice(0, -1), [...strokes.at(-1)!, at(event)]];
    }
  };
  const use = () => {
    const places = strokes.flat();
    const [xs, ys] = [places.map(([x]) => x), places.map(([, y]) => y)];
    const [left, top] = [Math.min(...xs), Math.min(...ys)];
    const [width, height] = [Math.max(Math.max(...xs) - left, 1), Math.max(Math.max(...ys) - top, 1)];
    const part = (value: number) => Math.round(value * 10_000) / 10_000;
    tools.sign({
      strokes: strokes.map((stroke) =>
        stroke.flatMap(([x, y]) => [part((x - left) / width), part((y - top) / height)]),
      ),
      // A flat line is no shape to pull at.
      ratio: Math.min(Math.max(width / height, 0.25), 12),
    });
  };
</script>

<section aria-labelledby="signature-pad">
  <h3 id="signature-pad" class="mb-2 text-sm">{$t('editor_markup_new_signature')}</h3>
  <canvas
    bind:this={canvas}
    width={WIDTH}
    height={HEIGHT}
    class="w-full cursor-crosshair touch-none rounded-xl bg-white"
    aria-label={$t('editor_markup_signature_hint')}
    onpointerdown={press}
    onpointermove={move}
    data-testid="signature-pad"
  ></canvas>
  <p class="my-3 text-xs opacity-70">{$t('editor_markup_signature_hint')}</p>
  <HStack>
    <Button shape="round" size="small" disabled={!isSigned} onclick={use}>{$t('editor_markup_signature_use')}</Button>
    <Button
      shape="round"
      size="small"
      variant="outline"
      color="secondary"
      disabled={strokes.length === 0}
      onclick={() => (strokes = [])}
    >
      {$t('clear')}
    </Button>
    <Button shape="round" size="small" variant="ghost" color="secondary" onclick={() => (tools.isSigning = false)}>
      {$t('cancel')}
    </Button>
  </HStack>
</section>
