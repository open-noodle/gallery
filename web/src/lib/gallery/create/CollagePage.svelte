<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import {
    TITLE_FONTS,
    drawCollage,
    inkOn,
    savedWidth,
    titleFont,
    toJpeg,
    type TitleFont,
  } from '#lib/gallery/create/collage-draw.ts';
  import { CollageEditor } from '#lib/gallery/create/collage-editor.svelte.ts';
  import { lookSample } from '#lib/gallery/create/collage-looks.ts';
  import { drawOnCollage } from '#lib/gallery/create/collage-markup.svelte.ts';
  import {
    BACKGROUNDS,
    LAYOUTS,
    MAX_PHOTOS,
    MAX_ZOOM,
    MIN_PHOTOS,
    PAGE_WIDTH,
    SHAPES,
    TITLE_SIZE,
    getFrames,
    pageHeight,
    type Box,
    type Frame,
    type Line,
    type TitlePlace,
  } from '#lib/gallery/create/collage.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { loadImageForCanvas } from '#lib/gallery/create/load-image.ts';
  import LookButton from '#lib/gallery/edit/LookButton.svelte';
  import MarkupLayer from '#lib/gallery/edit/MarkupLayer.svelte';
  import MarkupPanel from '#lib/gallery/edit/MarkupPanel.svelte';
  import { LOOK_IDS } from '#lib/gallery/edit/looks.ts';
  import { MarkupTools } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import { loadMarkupFonts } from '#lib/gallery/edit/markup.ts';
  import { Route } from '#lib/route.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { fileUploadHandler } from '#lib/utils/file-uploader.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetMediaSize, type AssetResponseDto } from '@immich/sdk';
  import { Alert, Button, Field, HStack, Icon, IconButton, Input, shortcuts } from '@immich/ui';
  import { mdiCheckCircle, mdiClose, mdiDownload, mdiRedo, mdiUndo } from '@mdi/js';
  import { DateTime } from 'luxon';
  import { untrack } from 'svelte';
  import { t, type Translations } from 'svelte-i18n';

  type Props = {
    pageTitle: string;
    photos: AssetResponseDto[];
    count: number;
    title: string;
  };

  let { pageTitle, photos, count, title }: Props = $props();

  // The route remounts the page for other photos.
  const editor = untrack(() => (photos.length >= MIN_PHOTOS ? new CollageEditor(photos, count) : undefined));
  if (editor) {
    editor.design.title = untrack(() => title);
  }

  const markup = editor?.markup;
  const tools = markup && new MarkupTools(markup);

  const TABS: { id: 'design' | 'looks' | 'markup'; label: Translations }[] = [
    { id: 'design', label: 'collage_design' },
    { id: 'looks', label: 'editor_looks' },
    { id: 'markup', label: 'editor_markup' },
  ];
  let tab = $state<(typeof TABS)[number]['id']>('design');
  const openTab = (id: typeof tab) => {
    tab = id;
    if (id === 'markup') {
      editor!.selected = undefined;
    }
  };

  let canvas = $state<HTMLCanvasElement>();
  let shownWidth = $state(0);
  let isSaving = $state(false);
  let savedId = $state<string>();
  /** Where the title was drawn. */
  let titleRect = $state.raw<Box>();
  let titleInput = $state<HTMLInputElement | null>(null);
  /** Counts the fonts that arrived, to draw again. */
  let fontsLoaded = $state(0);
  /** Where the pointer last was while it drags a photo, in pixels. */
  let drag: { index: number; x: number; y: number; hasMoved: boolean } | undefined;

  const DRAG_START = 4;
  const KEY_STEP = 25;
  const KEYS: Record<string, { x: number; y: number }> = {
    ArrowLeft: { x: -KEY_STEP, y: 0 },
    ArrowRight: { x: KEY_STEP, y: 0 },
    ArrowUp: { x: 0, y: -KEY_STEP },
    ArrowDown: { x: 0, y: KEY_STEP },
  };

  const loadImage = (asset: AssetResponseDto, size: AssetMediaSize) =>
    loadImageForCanvas(getAssetMediaUrl({ id: asset.id, size, cacheKey: asset.thumbhash }));

  const fontOf = (element: HTMLElement) => getComputedStyle(element).fontFamily || 'sans-serif';

  /** A canvas draws with another font while the wanted one is still loading. */
  const loadTitleFont = () => document.fonts.load(titleFont(editor!.design.titleFont, 20, fontOf(canvas!)));

  $effect(() => {
    if (canvas && editor?.design.title) {
      loadTitleFont()
        .then(() => fontsLoaded++)
        .catch(() => {});
    }
  });

  $effect(() => {
    for (const id of editor?.chosen ?? []) {
      const asset = photos.find((photo) => photo.id === id)!;
      if (untrack(() => editor!.images.has(id))) {
        continue;
      }
      loadImage(asset, AssetMediaSize.Preview)
        .then((image) => editor!.images.set(id, image))
        .catch((error) => handleError(error, $t('errors.failed_to_load_assets')));
    }
  });

  $effect(() => {
    void fontsLoaded;
    if (editor && canvas && shownWidth > 0) {
      const width = shownWidth * Math.min(window.devicePixelRatio || 1, 2);
      titleRect = drawCollage(canvas, editor.design, editor.drawn, { width, font: fontOf(canvas) });
    }
  });

  $effect(() => {
    if (markup) {
      markup.width = shownWidth;
    }
  });

  /** What the buttons of the looks show: the selected photo, or the first one that is there. */
  const sample = $derived.by(() => {
    const shown = editor?.drawn[editor.selected ?? 0]?.image ?? editor?.drawn.find(({ image }) => image)?.image;
    return tab === 'looks' && shown ? lookSample(shown) : null;
  });

  // A saved collage that is changed again is not the saved one anymore.
  $effect(() => {
    void [JSON.stringify(editor?.design), editor?.drawn, markup?.marks];
    savedId = undefined;
  });

  /** The collage in full size. A photo whose large version the browser cannot show is drawn from its preview. */
  const render = async () => {
    const large = await Promise.all(
      editor!.drawn.map(async ({ view, look }, index) => {
        const asset = photos.find(({ id }) => id === editor!.chosen[index])!;
        const image = await loadImage(asset, AssetMediaSize.Fullsize).catch(() =>
          loadImage(asset, AssetMediaSize.Preview),
        );
        return { image, view, look };
      }),
    );
    await loadTitleFont().catch(() => {});
    const marks = markup!.marks.filter(({ text }) => text === undefined || text.trim() !== '');
    await loadMarkupFonts(marks);
    const target = document.createElement('canvas');
    drawCollage(target, editor!.design, large, { width: savedWidth(editor!.design.ratio), font: fontOf(canvas!) });
    drawOnCollage(target, marks);
    const name = `collage-${DateTime.now().toFormat('yyyy-MM-dd-HHmmss')}.jpg`;
    return new File([await toJpeg(target)], name, { type: 'image/jpeg', lastModified: Date.now() });
  };

  const withFile = async (use: (file: File) => Promise<void> | void) => {
    isSaving = true;
    try {
      await use(await render());
    } catch (error) {
      handleError(error, $t('collage_save_failed'));
    } finally {
      isSaving = false;
    }
  };

  const save = () =>
    withFile(async (file) => {
      // The uploader shows its own errors.
      [savedId] = await fileUploadHandler({ files: [file] });
    });

  const download = () =>
    withFile((file) => {
      const link = document.createElement('a');
      link.href = URL.createObjectURL(file);
      link.download = file.name;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
    });

  const onPointerDown = (event: PointerEvent, index: number) => {
    if (event.button === 0) {
      drag = { index, x: event.clientX, y: event.clientY, hasMoved: false };
      (event.currentTarget as HTMLElement).setPointerCapture(event.pointerId);
    }
  };

  const onPointerMove = (event: PointerEvent) => {
    if (!drag || !editor) {
      return;
    }
    const [x, y] = [event.clientX - drag.x, event.clientY - drag.y];
    if (!drag.hasMoved && Math.hypot(x, y) < DRAG_START) {
      return;
    }
    editor.selected = drag.index;
    editor.drag(drag.index, { x: (x / shownWidth) * PAGE_WIDTH, y: (y / shownWidth) * PAGE_WIDTH });
    drag = { index: drag.index, x: event.clientX, y: event.clientY, hasMoved: true };
  };

  let wasDragged = false;
  const onPointerEnd = () => {
    wasDragged = drag?.hasMoved ?? false;
    drag = undefined;
  };

  const onClick = (index: number) => {
    // The click that ends a drag is not a tap.
    if (!wasDragged) {
      editor?.select(index);
    }
    wasDragged = false;
  };

  const onKeyDown = (event: KeyboardEvent, index: number) => {
    const by = KEYS[event.key];
    if (by && editor?.selected === index) {
      event.preventDefault();
      editor.drag(index, by);
    }
  };

  /** Follows a pointer from where it went down, in units of the page. */
  const follow = (event: PointerEvent, onMove: (by: { x: number; y: number }) => void, onTap?: () => void) => {
    if (event.button !== 0) {
      return;
    }
    const target = event.currentTarget as HTMLElement;
    let hasMoved = false;
    const move = (next: PointerEvent) => {
      const [x, y] = [next.clientX - event.clientX, next.clientY - event.clientY];
      hasMoved ||= Math.hypot(x, y) >= DRAG_START;
      if (hasMoved) {
        onMove({ x: (x / shownWidth) * PAGE_WIDTH, y: (y / shownWidth) * PAGE_WIDTH });
      }
    };
    const end = (next: PointerEvent) => {
      target.removeEventListener('pointermove', move);
      if (!hasMoved && next.type === 'pointerup') {
        onTap?.();
      }
    };
    target.setPointerCapture(event.pointerId);
    target.addEventListener('pointermove', move);
    target.addEventListener('pointerup', end, { once: true });
    target.addEventListener('pointercancel', end, { once: true });
  };

  const moveTitle = ({ x, y, width, height }: Box, by: { x: number; y: number }) =>
    editor!.moveTitle({
      x: (x + width / 2 + by.x) / PAGE_WIDTH,
      y: (y + height / 2 + by.y) / pageHeight(editor!.design),
    });

  const onTitlePointerDown = (event: PointerEvent, from: Box) =>
    follow(
      event,
      (by) => moveTitle(from, by),
      () => titleInput?.focus(),
    );

  const onTitleKeyDown = (event: KeyboardEvent, from: Box) => {
    const by = KEYS[event.key];
    if (by) {
      event.preventDefault();
      moveTitle(from, by);
    }
  };

  const onLinePointerDown = (event: PointerEvent, line: Line) => {
    event.stopPropagation();
    follow(event, (by) => editor!.moveLine(line, line.at + by[line.axis] / line.length));
  };

  const LINE_STEP = 0.02;
  const onLineKeyDown = (event: KeyboardEvent, line: Line) => {
    const by = KEYS[event.key]?.[line.axis];
    if (by) {
      event.preventDefault();
      editor!.moveLine(line, line.at + Math.sign(by) * LINE_STEP);
    }
  };

  const percent = (part: number) => `${part * 100}%`;
  const linePlace = ({ axis, box }: Line, ratio: number) => {
    const full = pageHeight({ ratio });
    return [
      `left: ${percent(box.x / PAGE_WIDTH)}`,
      `top: ${percent(box.y / full)}`,
      axis === 'x' ? `height: ${percent(box.height / full)}` : `width: ${percent(box.width / PAGE_WIDTH)}`,
    ].join(';');
  };

  /** Whether another line goes through its middle, where the handles of both would be. */
  const isCrossed = ({ axis, box }: Line, lines: Line[]) => {
    const [x, y] = [box.x + box.width / 2, box.y + box.height / 2];
    return lines.some(({ axis: otherAxis, box: other }) => {
      if (otherAxis === axis) {
        return false;
      }
      return axis === 'x'
        ? Math.abs(other.y - y) < 60 && other.x <= x && x <= other.x + other.width
        : Math.abs(other.x - x) < 60 && other.y <= y && y <= other.y + other.height;
    });
  };

  /** The outline of a frame that is not cut straight, in percent of its box. */
  const cornersOf = ({ x, y, width, height, outline }: Frame) =>
    outline?.map((point) => [((point.x - x) / width) * 100, ((point.y - y) / height) * 100]);

  const placeOf = (frame: Frame, ratio: number) => {
    const { x, y, width, height, turn = 0, isRound } = frame;
    const full = pageHeight({ ratio });
    return [
      `left: ${(x / PAGE_WIDTH) * 100}%`,
      `top: ${(y / full) * 100}%`,
      `width: ${(width / PAGE_WIDTH) * 100}%`,
      `height: ${(height / full) * 100}%`,
      `transform: rotate(${turn}deg)`,
      isRound ? 'border-radius: 50%' : '',
      frame.outline
        ? `clip-path: polygon(${cornersOf(frame)!
            .map(([left, top]) => `${left}% ${top}%`)
            .join(', ')})`
        : '',
    ].join(';');
  };

  const TITLE_PLACES: { id: TitlePlace; label: Translations }[] = [
    { id: 'below', label: 'collage_title_below' },
    { id: 'above', label: 'collage_title_above' },
    { id: 'free', label: 'collage_title_free' },
  ];
  const FONT_NAMES: Record<TitleFont, Translations> = {
    plain: 'collage_font_plain',
    serif: 'collage_font_serif',
    hand: 'collage_font_hand',
    typed: 'collage_font_typed',
  };
  const TITLE_COLORS = ['#ffffff', '#18191c', '#c2410c', '#b91c1c', '#1d4ed8', '#15803d'];

  const swatch =
    'size-9 shrink-0 rounded-full border border-gray-400 outline-offset-2 aria-pressed:outline-3 aria-pressed:outline-primary';
  const chip =
    'flex items-center justify-center rounded-xl border-2 border-transparent bg-gray-200 p-1.5 aria-pressed:border-primary dark:bg-gray-700';
</script>

{#snippet slider(label: string, value: number, max: number, onInput: (value: number) => void, min = 0, step = 1)}
  <label class="block text-sm">
    {label}
    <input
      type="range"
      class="mt-1 w-full"
      {min}
      {max}
      {step}
      {value}
      oninput={(event) => onInput(Number(event.currentTarget.value))}
    />
  </label>
{/snippet}

{#snippet anyColor(value: string, isUsed: boolean, onInput: (color: string) => void)}
  <label
    class="relative size-9 shrink-0 overflow-hidden rounded-full border border-gray-400 focus-within:outline-3 focus-within:outline-primary"
    class:outline-3={isUsed}
    class:outline-offset-2={isUsed}
    class:outline-primary={isUsed}
    style="background: conic-gradient(#f43, #fc3, #4c4, #3cd, #36f, #c3f, #f43)"
    title={$t('collage_any_color')}
  >
    <input
      type="color"
      class="absolute inset-0 size-full cursor-pointer opacity-0"
      aria-label={$t('collage_any_color')}
      {value}
      oninput={(event) => onInput(event.currentTarget.value)}
    />
  </label>
{/snippet}

<svelte:window
  {@attach shortcuts([
    { shortcut: { key: 'z', ctrl: true }, onShortcut: () => markup?.undo() },
    { shortcut: { key: 'z', meta: true }, onShortcut: () => markup?.undo() },
    { shortcut: { key: 'z', ctrl: true, shift: true }, onShortcut: () => markup?.redo() },
    { shortcut: { key: 'z', meta: true, shift: true }, onShortcut: () => markup?.redo() },
  ])}
/>

<UserPageLayout title={pageTitle}>
  {#snippet buttons()}
    {#if editor}
      <IconButton
        icon={mdiDownload}
        aria-label={$t('download')}
        shape="round"
        variant="ghost"
        color="secondary"
        disabled={isSaving}
        onclick={download}
      />
      <Button shape="round" size="small" loading={isSaving} onclick={save}>{$t('save')}</Button>
    {/if}
  {/snippet}

  {#if editor && markup && tools}
    {const design = $derived(editor.design)}
    {const frames = $derived(editor.frames)}
    {const selected = $derived(editor.selected)}
    <div class="mx-auto flex max-w-6xl flex-col gap-6 p-2 sm:p-4 lg:flex-row">
      <!-- On a small screen the collage stays in view over its controls, so it is not in a column of its own there. -->
      <div class="flex min-w-0 grow flex-col items-center gap-3 self-start max-lg:contents lg:sticky lg:top-4">
        {#if savedId}
          <Alert color="success" size="small" class="w-full" title={$t('collage_saved')}>
            <a class="underline" href={Route.viewAsset({ id: savedId })}>{$t('collage_view')}</a>
          </Alert>
        {/if}

        <div
          class="z-10 flex shrink-0 justify-center self-stretch [--high:56vh] max-lg:sticky max-lg:-top-2 max-lg:-mx-2 max-lg:bg-light max-lg:py-2 max-lg:[--high:42vh]"
        >
          <div
            class="relative shadow-lg"
            style="aspect-ratio: {design.ratio}; width: min(100%, var(--high) * {design.ratio})"
            bind:clientWidth={shownWidth}
          >
            <canvas bind:this={canvas} class="size-full" aria-hidden="true" data-testid="collage"></canvas>
            {#each frames as frame, index (index)}
              <button
                type="button"
                class="group absolute cursor-grab outline-offset-2 focus-visible:outline-3 focus-visible:outline-primary active:cursor-grabbing"
                class:outline-3={selected === index}
                class:outline-primary={selected === index}
                class:touch-none={selected === index}
                style={placeOf(frame, design.ratio)}
                aria-label={$t('collage_photo_number', { values: { number: index + 1 } })}
                aria-pressed={selected === index}
                disabled={tab === 'markup'}
                onpointerdown={(event) => onPointerDown(event, index)}
                onpointermove={onPointerMove}
                onpointerup={onPointerEnd}
                onpointercancel={onPointerEnd}
                onclick={() => onClick(index)}
                onkeydown={(event) => onKeyDown(event, index)}
              >
                {#if frame.outline}
                  <svg viewBox="0 0 100 100" preserveAspectRatio="none" class="size-full" aria-hidden="true">
                    <polygon
                      points={cornersOf(frame)!.join(' ')}
                      class="fill-transparent stroke-transparent stroke-6 group-focus-visible:stroke-primary group-aria-pressed:stroke-primary"
                      vector-effect="non-scaling-stroke"
                    />
                  </svg>
                {/if}
              </button>
            {/each}
            {#if selected === undefined && tab === 'design'}
              {#each editor.lines as line, index (`${line.id} ${index}`)}
                <div
                  role="slider"
                  tabindex="0"
                  class={[
                    'absolute touch-none rounded-sm focus-visible:outline-3 focus-visible:outline-primary',
                    line.axis === 'x'
                      ? 'w-6 -translate-x-1/2 cursor-col-resize'
                      : 'h-6 -translate-y-1/2 cursor-row-resize',
                  ]}
                  style={linePlace(line, design.ratio)}
                  aria-label={$t('collage_move_line')}
                  aria-orientation={line.axis === 'x' ? 'horizontal' : 'vertical'}
                  aria-valuemin={Math.round(line.min * 100)}
                  aria-valuemax={Math.round(line.max * 100)}
                  aria-valuenow={Math.round(line.at * 100)}
                  onpointerdown={(event) => onLinePointerDown(event, line)}
                  onkeydown={(event) => onLineKeyDown(event, line)}
                >
                  <span
                    class={[
                      'absolute -translate-1/2 rounded-full border border-white bg-primary shadow-sm',
                      line.axis === 'x' ? 'left-1/2 h-9 max-h-1/2 w-2' : 'top-1/2 h-2 w-9 max-w-1/2',
                    ]}
                    style="{line.axis === 'x' ? 'top' : 'left'}: {isCrossed(line, editor.lines) ? 25 : 50}%"
                  ></span>
                </div>
              {/each}
            {/if}
            {#if titleRect && tab !== 'markup'}
              {const rect = $derived(titleRect)}
              <button
                type="button"
                class="absolute cursor-move touch-none rounded-sm outline-1 outline-transparent outline-dashed hover:outline-primary focus-visible:outline-3 focus-visible:outline-primary"
                style={placeOf(rect, design.ratio)}
                aria-label={$t('collage_move_title')}
                onpointerdown={(event) => onTitlePointerDown(event, rect)}
                onkeydown={(event) => onTitleKeyDown(event, rect)}
              ></button>
            {/if}
            <MarkupLayer {tools} isActive={tab === 'markup'} />
          </div>
        </div>

        {#if tab === 'design'}
          <div class="flex min-h-14 w-full max-w-xl items-center gap-4 max-lg:order-2">
            {#if selected === undefined}
              <p class="grow text-center text-sm text-gray-600 dark:text-gray-300">
                {$t('collage_hint')}
                {#if editor.lines.length > 0}
                  {$t('collage_line_hint')}
                {/if}
              </p>
            {:else}
              <div class="grow">
                {@render slider(
                  $t('collage_zoom'),
                  editor.viewOf(editor.chosen[selected]).zoom,
                  MAX_ZOOM,
                  (value) => editor.zoom(selected, value),
                  1,
                  0.01,
                )}
              </div>
              <Button
                size="small"
                shape="round"
                variant="outline"
                color="secondary"
                disabled={!editor.canRemove}
                onclick={() => editor.remove(selected)}
              >
                {$t('remove')}
              </Button>
              <IconButton
                icon={mdiClose}
                aria-label={$t('close')}
                shape="round"
                variant="ghost"
                color="secondary"
                onclick={() => (editor.selected = undefined)}
              />
            {/if}
          </div>

          <div class="w-full max-lg:order-2">
            <p class="mb-2 text-sm">
              {selected === undefined
                ? $t('collage_count', { values: { count: editor.chosen.length, total: MAX_PHOTOS } })
                : $t('collage_replace_hint')}
            </p>
            <div class="flex immich-scrollbar gap-2 overflow-x-auto p-1 pb-2" data-testid="collage-strip">
              {#each photos as photo (photo.id)}
                {const isChosen = $derived(editor.chosen.includes(photo.id))}
                <button
                  type="button"
                  class="relative size-16 shrink-0 overflow-hidden rounded-lg outline-offset-1 disabled:opacity-40 aria-pressed:outline-2 aria-pressed:outline-primary"
                  aria-pressed={isChosen}
                  aria-label={$getAltText(toTimelineAsset(photo))}
                  disabled={selected === undefined && (isChosen ? !editor.canRemove : !editor.canAdd)}
                  onclick={() => editor.choose(photo.id)}
                >
                  <img
                    src={getAssetMediaUrl({ id: photo.id, cacheKey: photo.thumbhash })}
                    alt=""
                    class="size-full object-cover"
                  />
                  {#if isChosen}
                    <span class="absolute inset-e-0.5 top-0.5 rounded-full bg-white text-primary">
                      <Icon icon={mdiCheckCircle} size="18" aria-hidden />
                    </span>
                  {/if}
                </button>
              {/each}
            </div>
          </div>
        {/if}
      </div>

      <div
        class="flex shrink-0 flex-col gap-5 max-lg:contents lg:w-80 max-lg:[&_button]:scroll-mt-[48vh] max-lg:[&_input]:scroll-mt-[48vh]"
      >
        <div class="flex flex-wrap gap-2 max-lg:order-1" role="group" aria-label={$t('collage_tabs')}>
          {#each TABS as { id, label } (id)}
            <Button
              class="min-w-fit flex-1"
              shape="round"
              size="small"
              aria-pressed={tab === id}
              color={tab === id ? 'primary' : 'secondary'}
              variant={tab === id ? 'filled' : 'outline'}
              onclick={() => openTab(id)}
            >
              {$t(label)}
            </Button>
          {/each}
        </div>
        <div class="flex flex-col gap-5 max-lg:order-3 max-lg:[--markup-top:48vh]">
          {#if tab === 'design'}
            <div role="group" aria-label={$t('collage_layout')}>
              <p class="mb-2 text-sm">{$t('collage_layout')}</p>
              <div class="grid grid-cols-6 gap-2 lg:grid-cols-3">
                {#each LAYOUTS as layout, index (layout.id)}
                  <button
                    type="button"
                    class={chip}
                    aria-pressed={design.layoutId === layout.id}
                    aria-label={$t('collage_layout_number', { values: { number: index + 1 } })}
                    onclick={() => editor.setLayout(layout.id)}
                  >
                    <svg viewBox="0 0 {PAGE_WIDTH} {pageHeight(design)}" class="h-14 w-full" aria-hidden="true">
                      {#each getFrames( layout.id, editor.chosen.length, { ratio: design.ratio, gap: 30, hasTitle: false } ) as { x, y, width, height, turn = 0, isRound, outline, rim } (`${x} ${y}`)}
                        {#if outline}
                          <polygon
                            points={outline.map((point) => `${point.x},${point.y}`).join(' ')}
                            class="fill-gray-500 dark:fill-gray-300"
                          />
                        {:else}
                          <rect
                            {x}
                            {y}
                            {width}
                            {height}
                            rx={isRound ? width / 2 : 20}
                            transform="rotate({turn} {x + width / 2} {y + height / 2})"
                            class="fill-gray-500 dark:fill-gray-300 {rim ? 'stroke-gray-200 dark:stroke-gray-700' : ''}"
                            stroke-width={rim ? 60 : 0}
                            paint-order="stroke"
                          />
                        {/if}
                      {/each}
                    </svg>
                  </button>
                {/each}
              </div>
            </div>

            <div role="group" aria-label={$t('collage_shape')}>
              <p class="mb-2 text-sm">{$t('collage_shape')}</p>
              <div class="flex gap-2">
                {#each SHAPES as shape (shape.id)}
                  <button
                    type="button"
                    class="{chip} h-14 grow flex-col gap-1 text-xs"
                    aria-pressed={design.ratio === shape.ratio}
                    onclick={() => (design.ratio = shape.ratio)}
                  >
                    <span
                      class="block rounded-sm border-2 border-current"
                      style="aspect-ratio: {shape.ratio}; {shape.ratio > 1 ? 'width' : 'height'}: 22px"
                    ></span>
                    {shape.label}
                  </button>
                {/each}
              </div>
            </div>

            <div role="group" aria-label={$t('collage_background')}>
              <p class="mb-2 text-sm">{$t('collage_background')}</p>
              <div class="flex flex-wrap gap-1.5">
                {#each BACKGROUNDS as background, index (background)}
                  <button
                    type="button"
                    class={swatch}
                    style="background: {background}"
                    aria-pressed={design.background === background}
                    aria-label={$t('collage_background_number', { values: { number: index + 1 } })}
                    onclick={() => (design.background = background)}
                  ></button>
                {/each}
                {@render anyColor(
                  design.background,
                  BACKGROUNDS.every((background) => background !== design.background),
                  (color) => (design.background = color),
                )}
              </div>
            </div>

            {@render slider($t('collage_spacing'), design.gap, 40, (value) => (design.gap = value))}
            {@render slider($t('collage_corners'), design.corners, 80, (value) => (design.corners = value))}

            <Field label={$t('collage_title')}>
              <Input bind:value={design.title} bind:ref={titleInput} maxlength={80} />
            </Field>
            {#if design.title.trim()}
              <div class="flex flex-col gap-4">
                <div class="flex flex-wrap gap-2">
                  {#each TITLE_PLACES as place (place.id)}
                    <button
                      type="button"
                      class="{chip} grow px-2 text-sm"
                      aria-pressed={(design.titlePlace ?? 'below') === place.id}
                      onclick={() => (design.titlePlace = place.id)}
                    >
                      {$t(place.label)}
                    </button>
                  {/each}
                </div>
                {@render slider(
                  $t('collage_title_size'),
                  design.titleSize ?? TITLE_SIZE.start,
                  TITLE_SIZE.max,
                  (value) => (design.titleSize = value),
                  TITLE_SIZE.min,
                )}
                <div class="grid grid-cols-2 gap-2">
                  {#each Object.keys(TITLE_FONTS) as TitleFont[] as font (font)}
                    <button
                      type="button"
                      class="{chip} min-h-10 px-2"
                      style="font: {titleFont(font, 15, 'inherit')}"
                      aria-pressed={(design.titleFont ?? 'plain') === font}
                      onclick={() => (design.titleFont = font)}
                    >
                      {$t(FONT_NAMES[font])}
                    </button>
                  {/each}
                </div>
                <div role="group" aria-label={$t('collage_title_color')}>
                  <p class="mb-2 text-sm">{$t('collage_title_color')}</p>
                  <div class="flex flex-wrap items-center gap-2">
                    <button
                      type="button"
                      class="{chip} px-2 text-sm"
                      aria-pressed={!design.titleColor}
                      onclick={() => (design.titleColor = undefined)}
                    >
                      {$t('collage_color_auto')}
                    </button>
                    {#each TITLE_COLORS as color, index (color)}
                      <button
                        type="button"
                        class={swatch}
                        style="background: {color}"
                        aria-pressed={design.titleColor === color}
                        aria-label={$t('collage_color_number', { values: { number: index + 1 } })}
                        onclick={() => (design.titleColor = color)}
                      ></button>
                    {/each}
                    {@render anyColor(
                      design.titleColor ?? inkOn(design.background),
                      !!design.titleColor && !TITLE_COLORS.includes(design.titleColor),
                      (color) => (design.titleColor = color),
                    )}
                  </div>
                </div>
              </div>
            {/if}
          {:else if tab === 'looks'}
            {const look = $derived(editor.look)}
            <HStack class="justify-between gap-3">
              <p class="text-sm">
                {selected === undefined
                  ? $t('collage_look_all')
                  : $t('collage_look_one', { values: { number: selected + 1 } })}
              </p>
              {#if selected !== undefined}
                <Button
                  size="small"
                  shape="round"
                  variant="outline"
                  color="secondary"
                  class="shrink-0"
                  onclick={() => (editor.selected = undefined)}
                >
                  {$t('all_photos')}
                </Button>
              {/if}
            </HStack>
            <div class="grid grid-cols-4 gap-3 lg:grid-cols-3">
              <LookButton {sample} invert={false} isSelected={!look} onclick={() => editor.setLook()} />
              {#each LOOK_IDS as id (id)}
                <LookButton
                  look={id}
                  {sample}
                  invert={false}
                  isSelected={look?.id === id}
                  onclick={() => editor.setLook({ id, strength: 100 })}
                />
              {/each}
            </div>
            {#if look}
              {@render slider(
                $t('editor_strength'),
                look.strength,
                100,
                (strength) => editor.setLook({ ...look, strength }),
                10,
              )}
            {/if}
          {:else}
            <MarkupPanel {tools}>
              {#snippet history()}
                <IconButton
                  shape="round"
                  variant="ghost"
                  color="secondary"
                  size="small"
                  icon={mdiUndo}
                  aria-label={$t('undo')}
                  disabled={!markup.canUndo}
                  onclick={() => markup.undo()}
                />
                <IconButton
                  shape="round"
                  variant="ghost"
                  color="secondary"
                  size="small"
                  icon={mdiRedo}
                  aria-label={$t('redo')}
                  disabled={!markup.canRedo}
                  onclick={() => markup.redo()}
                />
              {/snippet}
            </MarkupPanel>
          {/if}
        </div>
      </div>
    </div>
  {:else}
    <div class="flex flex-col items-center gap-4 py-24 text-center">
      <p>{$t('collage_too_few')}</p>
      <Button href={CreateRoute.create()} shape="round">{$t('create')}</Button>
    </div>
  {/if}
</UserPageLayout>
