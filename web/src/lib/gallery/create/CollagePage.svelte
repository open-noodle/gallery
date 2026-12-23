<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import { drawCollage, pageOf, savedWidth, toJpeg } from '#lib/gallery/create/collage-draw.ts';
  import { CollageEditor } from '#lib/gallery/create/collage-editor.svelte.ts';
  import {
    BACKGROUNDS,
    LAYOUTS,
    MAX_PHOTOS,
    MAX_ZOOM,
    MIN_PHOTOS,
    PAGE_WIDTH,
    SHAPES,
    getFrames,
    pageHeight,
    type Frame,
  } from '#lib/gallery/create/collage.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { Route } from '#lib/route.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { fileUploadHandler } from '#lib/utils/file-uploader.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetMediaSize, type AssetResponseDto } from '@immich/sdk';
  import { Alert, Button, Field, Icon, IconButton, Input } from '@immich/ui';
  import { mdiCheckCircle, mdiClose, mdiDownload } from '@mdi/js';
  import { DateTime } from 'luxon';
  import { untrack } from 'svelte';
  import { t } from 'svelte-i18n';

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

  let canvas = $state<HTMLCanvasElement>();
  let shownWidth = $state(0);
  let isSaving = $state(false);
  let savedId = $state<string>();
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

  const loadImage = async (asset: AssetResponseDto, size: AssetMediaSize) => {
    const image = new Image();
    image.src = getAssetMediaUrl({ id: asset.id, size, cacheKey: asset.thumbhash });
    await image.decode();
    return image;
  };

  const fontOf = (element: HTMLElement) => getComputedStyle(element).fontFamily || 'sans-serif';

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
    if (editor && canvas && shownWidth > 0) {
      const width = shownWidth * Math.min(window.devicePixelRatio || 1, 2);
      drawCollage(canvas, editor.design, editor.drawn, { width, font: fontOf(canvas) });
    }
  });

  // A saved collage that is changed again is not the saved one anymore.
  $effect(() => {
    void [JSON.stringify(editor?.design), editor?.drawn];
    savedId = undefined;
  });

  /** The collage in full size. A photo whose large version the browser cannot show is drawn from its preview. */
  const render = async () => {
    const large = await Promise.all(
      editor!.drawn.map(async ({ view }, index) => {
        const asset = photos.find(({ id }) => id === editor!.chosen[index])!;
        const image = await loadImage(asset, AssetMediaSize.Fullsize).catch(() =>
          loadImage(asset, AssetMediaSize.Preview),
        );
        return { image, view };
      }),
    );
    const target = document.createElement('canvas');
    drawCollage(target, editor!.design, large, { width: savedWidth(editor!.design.ratio), font: fontOf(canvas!) });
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

  const placeOf = ({ x, y, width, height, turn = 0, isRound }: Frame, ratio: number) => {
    const full = pageHeight({ ratio });
    return [
      `left: ${(x / PAGE_WIDTH) * 100}%`,
      `top: ${(y / full) * 100}%`,
      `width: ${(width / PAGE_WIDTH) * 100}%`,
      `height: ${(height / full) * 100}%`,
      `transform: rotate(${turn}deg)`,
      isRound ? 'border-radius: 50%' : '',
    ].join(';');
  };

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

  {#if editor}
    {const design = $derived(editor.design)}
    {const frames = $derived(editor.frames)}
    {const selected = $derived(editor.selected)}
    <div class="mx-auto flex max-w-6xl flex-col gap-6 p-2 sm:p-4 lg:flex-row">
      <div class="flex min-w-0 grow flex-col items-center gap-3">
        {#if savedId}
          <Alert color="success" size="small" class="w-full" title={$t('collage_saved')}>
            <a class="underline" href={Route.viewAsset({ id: savedId })}>{$t('collage_view')}</a>
          </Alert>
        {/if}

        <div
          class="relative shadow-lg"
          style="aspect-ratio: {design.ratio}; width: min(100%, {56 * design.ratio}vh)"
          bind:clientWidth={shownWidth}
        >
          <canvas bind:this={canvas} class="size-full" aria-hidden="true" data-testid="collage"></canvas>
          {#each frames as frame, index (index)}
            <button
              type="button"
              class="absolute cursor-grab outline-offset-2 focus-visible:outline-3 focus-visible:outline-primary active:cursor-grabbing"
              class:outline-3={selected === index}
              class:outline-primary={selected === index}
              class:touch-none={selected === index}
              style={placeOf(frame, design.ratio)}
              aria-label={$t('collage_photo_number', { values: { number: index + 1 } })}
              aria-pressed={selected === index}
              onpointerdown={(event) => onPointerDown(event, index)}
              onpointermove={onPointerMove}
              onpointerup={onPointerEnd}
              onpointercancel={onPointerEnd}
              onclick={() => onClick(index)}
              onkeydown={(event) => onKeyDown(event, index)}
            ></button>
          {/each}
        </div>

        <div class="flex min-h-14 w-full max-w-xl items-center gap-4">
          {#if selected === undefined}
            <p class="grow text-center text-sm text-gray-600 dark:text-gray-300">{$t('collage_hint')}</p>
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

        <div class="w-full">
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
      </div>

      <div class="flex shrink-0 flex-col gap-5 lg:w-72">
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
                  {#each getFrames( layout.id, editor.chosen.length, { ...pageOf(design), gap: 30 } ) as { x, y, width, height, turn = 0, isRound } (`${x} ${y}`)}
                    <rect
                      {x}
                      {y}
                      {width}
                      {height}
                      rx={isRound ? width / 2 : 20}
                      transform="rotate({turn} {x + width / 2} {y + height / 2})"
                      class="fill-gray-500 dark:fill-gray-300"
                    />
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
          <div class="flex gap-2">
            {#each BACKGROUNDS as background, index (background)}
              <button
                type="button"
                class="size-9 rounded-full border border-gray-400 outline-offset-2 aria-pressed:outline-3 aria-pressed:outline-primary"
                style="background: {background}"
                aria-pressed={design.background === background}
                aria-label={$t('collage_background_number', { values: { number: index + 1 } })}
                onclick={() => (design.background = background)}
              ></button>
            {/each}
          </div>
        </div>

        {@render slider($t('collage_spacing'), design.gap, 40, (value) => (design.gap = value))}
        {@render slider($t('collage_corners'), design.corners, 80, (value) => (design.corners = value))}

        <Field label={$t('collage_title')}>
          <Input bind:value={design.title} maxlength={80} />
        </Field>
      </div>
    </div>
  {:else}
    <div class="flex flex-col items-center gap-4 py-24 text-center">
      <p>{$t('collage_too_few')}</p>
      <Button href={CreateRoute.create()} shape="round">{$t('create')}</Button>
    </div>
  {/if}
</UserPageLayout>
