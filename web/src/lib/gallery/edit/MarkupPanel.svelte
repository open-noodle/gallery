<script lang="ts">
  import AdjustHistory from '#lib/gallery/edit/AdjustHistory.svelte';
  import AdjustSteps from '#lib/gallery/edit/AdjustSteps.svelte';
  import SignaturePad from '#lib/gallery/edit/SignaturePad.svelte';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import {
    ADDED,
    DRAWING_TOOLS,
    MARKUP_COLORS,
    markupTools,
    type AddedKind,
    type MarkupTool,
  } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import { FILLABLE, markupFont } from '#lib/gallery/edit/markup.ts';
  import { editorShowsEverything } from '#lib/gallery/stores/preferences.store.ts';
  import { MarkupFont, MarkupKind } from '@immich/sdk';
  import { Button, Field, HStack, Icon, Switch } from '@immich/ui';
  import {
    mdiArrowTopRight,
    mdiCircleOutline,
    mdiCursorDefaultOutline,
    mdiDraw,
    mdiEraser,
    mdiFormatText,
    mdiFountainPenTip,
    mdiMagnifyPlusOutline,
    mdiMarker,
    mdiMessageOutline,
    mdiPencil,
    mdiRuler,
    mdiSquareOutline,
    mdiStarOutline,
    mdiTrashCanOutline,
    mdiVectorLine,
  } from '@mdi/js';
  import { onDestroy, tick } from 'svelte';
  import { t } from 'svelte-i18n';

  /** Drawing on the photo, after Markup on the iPhone. */
  const TOOL_ICONS: Record<MarkupTool, string> = {
    pen: mdiFountainPenTip,
    highlighter: mdiMarker,
    pencil: mdiPencil,
    eraser: mdiEraser,
    select: mdiCursorDefaultOutline,
  };
  const ADDED_ICONS: Record<AddedKind, string> = {
    text: mdiFormatText,
    arrow: mdiArrowTopRight,
    line: mdiVectorLine,
    box: mdiSquareOutline,
    oval: mdiCircleOutline,
    star: mdiStarOutline,
    bubble: mdiMessageOutline,
    magnifier: mdiMagnifyPlusOutline,
    signature: mdiDraw,
  };
  const tools: MarkupTool[] = [...DRAWING_TOOLS, 'eraser', 'select'];
  const colors = Object.entries(MARKUP_COLORS) as [keyof typeof MARKUP_COLORS, string][];

  let input = $state<HTMLTextAreaElement>();
  let options = $state<HTMLElement>();

  const { selected, drawing } = $derived(markupTools);
  const isText = $derived(selected?.kind === MarkupKind.Text);
  const color = $derived(selected?.color ?? markupTools.color);
  const width = $derived(selected?.width ?? (drawing ? markupTools.widths[drawing] : 0));
  const opacity = $derived(selected?.opacity ?? (drawing ? markupTools.opacities[drawing] : 0));
  const hint = $derived.by(() => {
    if (markupTools.tool === 'eraser') {
      return $t('editor_markup_hint_eraser');
    }
    if (markupTools.tool === 'select') {
      return selected ? undefined : $t('editor_markup_hint_select');
    }
    return markupTools.isRuler ? $t('editor_markup_hint_ruler') : $t('editor_markup_hint_draw');
  });

  const add = async (kind: AddedKind) => {
    markupTools.add(kind, kind === MarkupKind.Text ? $t('editor_markup_your_text') : '');
    await tick();
    if (kind === MarkupKind.Text) {
      input?.select();
    }
    // On a phone, Add is below what can be changed about what was added.
    options?.scrollIntoView({ block: 'start' });
  };
  const setWidth = (value: number, isDone: boolean) => {
    if (drawing) {
      markupTools.widths[drawing] = value;
    } else {
      markupTools.change({ width: value }, isDone);
    }
  };
  const setOpacity = (value: number, isDone: boolean) => {
    if (drawing) {
      markupTools.opacities[drawing] = value;
    } else {
      markupTools.change({ opacity: value }, isDone);
    }
  };
  /** Enter saves the edit and closes the editor (EditorPanel); in here it only presses a button or starts a line. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };

  onDestroy(() => markupTools.choose(markupTools.drawing ?? MarkupKind.Pen));

  const tool =
    'flex h-16 min-w-0 flex-col items-center justify-center gap-1 rounded-xl border-2 border-transparent bg-white/10 px-1 text-xs hover:bg-white/15 disabled:opacity-40 aria-pressed:border-primary';
  const swatch =
    'size-9 shrink-0 rounded-full border border-gray-400 outline-offset-2 aria-pressed:outline-3 aria-pressed:outline-primary';
</script>

{#snippet slider(
  label: string,
  value: number,
  range: { min: number; max: number },
  unit: string,
  onChange: (value: number, isDone: boolean) => void,
)}
  <label class="block text-sm">
    <span class="mb-2 flex items-center justify-between">
      <span>{label}</span>
      <span class="tabular-nums opacity-70">{Math.round(value)}{unit}</span>
    </span>
    <input
      type="range"
      min={range.min}
      max={range.max}
      {value}
      oninput={({ currentTarget }) => onChange(Number(currentTarget.value), false)}
      onchange={({ currentTarget }) => onChange(Number(currentTarget.value), true)}
      aria-label={label}
      class="w-full"
    />
  </label>
{/snippet}

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="mt-5 flex flex-col gap-5" onkeydown={keepEnter}>
  <HStack class="justify-end">
    <AdjustHistory />
  </HStack>

  <div class="grid grid-cols-3 gap-2" role="group" aria-label={$t('editor_markup_tools')}>
    {#each tools as id (id)}
      <button
        type="button"
        class={tool}
        aria-pressed={markupTools.tool === id && !markupTools.isSigning}
        onclick={() => markupTools.choose(id)}
      >
        <Icon icon={TOOL_ICONS[id]} size="22" />
        <span class="max-w-full truncate">{$t(`editor_markup_${id}`)}</span>
      </button>
    {/each}
    <button type="button" class={tool} aria-pressed={markupTools.isRuler} onclick={() => markupTools.toggleRuler()}>
      <Icon icon={mdiRuler} size="22" />
      <span class="max-w-full truncate">{$t('editor_markup_ruler')}</span>
    </button>
  </div>

  <div bind:this={options} class="flex scroll-mt-20 flex-col gap-5">
    {#if markupTools.isSigning}
      <SignaturePad />
    {:else}
      {#if hint}
        <p class="text-xs opacity-70">{hint}</p>
      {/if}

      {#if isText && selected}
        <textarea
          bind:this={input}
          class="w-full resize-none rounded-xl bg-white/10 px-3 py-2 text-base"
          rows="2"
          maxlength="500"
          aria-label={$t('editor_markup_text')}
          value={selected.text}
          oninput={({ currentTarget }) => markupTools.change({ text: currentTarget.value }, false)}
          onblur={() => markupTools.finishText()}></textarea>
        <div class="grid grid-cols-2 gap-2" role="group" aria-label={$t('editor_markup_font')}>
          {#each Object.values(MarkupFont) as font (font)}
            <button
              type="button"
              class="{tool} h-10"
              style="font: {markupFont(font, 15, 'inherit')}"
              aria-pressed={(selected.font ?? MarkupFont.Plain) === font}
              onclick={() => markupTools.change({ font })}
            >
              {$t(`editor_markup_font_${font}`)}
            </button>
          {/each}
        </div>
      {/if}

      {#if selected || drawing}
        <div class="flex flex-wrap gap-2.5" role="group" aria-label={$t('color')}>
          {#each colors as [name, value] (name)}
            <button
              type="button"
              class={swatch}
              style="background: {value}"
              aria-pressed={color === value}
              aria-label={$t(`editor_markup_${name}`)}
              onclick={() => markupTools.setColor(value)}
            ></button>
          {/each}
          <label
            class={[
              'relative size-9 shrink-0 overflow-hidden rounded-full border border-gray-400 outline-offset-2 focus-within:outline-3 focus-within:outline-primary',
              colors.every(([, value]) => value !== color) && 'outline-3 outline-primary',
            ]}
            style="background: conic-gradient(red, yellow, lime, aqua, blue, magenta, red)"
            title={$t('editor_markup_any_color')}
          >
            <input
              type="color"
              class="absolute inset-0 size-full cursor-pointer opacity-0"
              value={color}
              aria-label={$t('editor_markup_any_color')}
              oninput={({ currentTarget }) => markupTools.setColor(currentTarget.value, false)}
              onchange={({ currentTarget }) => markupTools.setColor(currentTarget.value)}
            />
          </label>
        </div>

        {@render slider(
          isText ? $t('editor_markup_size') : $t('editor_markup_thickness'),
          width,
          isText ? { min: 15, max: 250 } : { min: 1, max: 60 },
          '',
          setWidth,
        )}
        {@render slider($t('editor_markup_opacity'), opacity, { min: 10, max: 100 }, '%', setOpacity)}
      {/if}

      {#if selected}
        {#if FILLABLE.has(selected.kind)}
          <Field label={isText ? $t('editor_markup_text_background') : $t('editor_markup_fill')}>
            <Switch checked={!!selected.filled} onCheckedChange={(filled) => markupTools.change({ filled })} />
          </Field>
        {/if}
        <HStack>
          <Button
            shape="round"
            size="small"
            color="secondary"
            variant="outline"
            leadingIcon={mdiTrashCanOutline}
            onclick={() => markupTools.removeSelected()}
          >
            {$t('delete')}
          </Button>
          {#if selected.kind === MarkupKind.Signature}
            <Button
              shape="round"
              size="small"
              color="secondary"
              variant="outline"
              leadingIcon={mdiDraw}
              onclick={() => {
                markupTools.removeSelected();
                markupTools.isSigning = true;
              }}
            >
              {$t('editor_markup_new_signature')}
            </Button>
          {/if}
        </HStack>
      {/if}
    {/if}
  </div>

  <section aria-labelledby="markup-add">
    <h3 id="markup-add" class="mb-3 text-sm">{$t('add')}</h3>
    <div class="grid grid-cols-3 gap-2">
      {#each ADDED as kind (kind)}
        <button
          type="button"
          class={tool}
          disabled={kind === MarkupKind.Magnifier && !imageAdjustManager.hasPixels}
          onclick={() => add(kind)}
        >
          <Icon icon={ADDED_ICONS[kind]} size="22" />
          <span class="max-w-full truncate">{$t(`editor_markup_${kind}`)}</span>
        </button>
      {/each}
    </div>
    {#if imageAdjustManager.isPixelsBlocked}
      <p class="mt-3 text-xs opacity-70">{$t('editor_markup_magnifier_unavailable')}</p>
    {/if}
  </section>

  {#if $editorShowsEverything}
    <AdjustSteps />
  {/if}
</div>
