<script lang="ts">
  import SignaturePad from '#lib/gallery/edit/SignaturePad.svelte';
  import StickerPicker from '#lib/gallery/edit/StickerPicker.svelte';
  import {
    ADDED,
    DRAWING_TOOLS,
    MARKUP_COLORS,
    type AddedKind,
    type MarkupTool,
    type MarkupTools,
  } from '#lib/gallery/edit/markup-tools.svelte.ts';
  import { FILLABLE, SIZED, TEXT_SIZE, isSticker, markupFont } from '#lib/gallery/edit/markup.ts';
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
    mdiStickerEmoji,
    mdiTrashCanOutline,
    mdiVectorLine,
  } from '@mdi/js';
  import { onDestroy, tick, type Snippet } from 'svelte';
  import { t } from 'svelte-i18n';

  /** Drawing on a photo or a collage, after Markup on the iPhone. `history` goes above the tools, `children` below. */
  type Props = { tools: MarkupTools; history: Snippet; children?: Snippet };
  let { tools, history, children }: Props = $props();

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
  const choices: MarkupTool[] = [...DRAWING_TOOLS, 'eraser', 'select'];
  const colors = Object.entries(MARKUP_COLORS) as [keyof typeof MARKUP_COLORS, string][];

  let input = $state<HTMLTextAreaElement>();
  let options = $state<HTMLElement>();

  const { selected, drawing } = $derived(tools);
  const isText = $derived(selected?.kind === MarkupKind.Text);
  /** An emoji or a picture has its own colors, and no words. */
  const isPlainSticker = $derived(!!selected && (isSticker(selected) || selected.kind === MarkupKind.Picture));
  const isSized = $derived(!!selected && SIZED.has(selected.kind));
  const { magnifier } = $derived(tools.target);
  const added = $derived(ADDED.filter((kind) => magnifier || kind !== MarkupKind.Magnifier));
  const color = $derived(selected?.color ?? tools.color);
  const width = $derived(selected?.width ?? (drawing ? tools.widths[drawing] : 0));
  const opacity = $derived(selected?.opacity ?? (drawing ? tools.opacities[drawing] : 0));
  const hint = $derived.by(() => {
    if (tools.tool === 'eraser') {
      return $t('editor_markup_hint_eraser');
    }
    if (tools.tool === 'select') {
      return selected ? undefined : $t('editor_markup_hint_select');
    }
    return tools.isRuler ? $t('editor_markup_hint_ruler') : $t('editor_markup_hint_draw');
  });

  const add = async (kind: AddedKind) => {
    tools.add(kind, kind === MarkupKind.Text ? $t('editor_markup_your_text') : '');
    await tick();
    if (kind === MarkupKind.Text) {
      input?.select();
    }
    // On a phone, Add is below what can be changed about what was added.
    options?.scrollIntoView({ block: 'start' });
  };
  const toggleStickers = async () => {
    tools.toggleStickers();
    await tick();
    options?.scrollIntoView({ block: 'start' });
  };
  const setWidth = (value: number, isDone: boolean) => {
    if (drawing) {
      tools.widths[drawing] = value;
    } else {
      tools.change({ width: value }, isDone);
    }
  };
  const setOpacity = (value: number, isDone: boolean) => {
    if (drawing) {
      tools.opacities[drawing] = value;
    } else {
      tools.change({ opacity: value }, isDone);
    }
  };
  /** Enter saves the edit and closes the editor (EditorPanel); in here it only presses a button or starts a line. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };

  onDestroy(() => tools.choose(tools.drawing ?? MarkupKind.Pen));

  const tool =
    'flex h-16 min-w-0 flex-col items-center justify-center gap-1 rounded-xl border-2 border-transparent bg-gray-200 px-1 text-xs hover:bg-gray-300 dark:bg-white/10 dark:hover:bg-white/15 disabled:opacity-40 aria-pressed:border-primary';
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
<div class="flex flex-col gap-5" onkeydown={keepEnter}>
  <HStack class="justify-end">
    {@render history()}
  </HStack>

  <div class="grid grid-cols-3 gap-2" role="group" aria-label={$t('editor_markup_tools')}>
    {#each choices as id (id)}
      <button
        type="button"
        class={tool}
        aria-pressed={tools.tool === id && !tools.isSigning}
        onclick={() => tools.choose(id)}
      >
        <Icon icon={TOOL_ICONS[id]} size="22" />
        <span class="max-w-full truncate">{$t(`editor_markup_${id}`)}</span>
      </button>
    {/each}
    <button type="button" class={tool} aria-pressed={tools.isRuler} onclick={() => tools.toggleRuler()}>
      <Icon icon={mdiRuler} size="22" />
      <span class="max-w-full truncate">{$t('editor_markup_ruler')}</span>
    </button>
  </div>

  <div bind:this={options} class="flex scroll-mt-(--markup-top,5rem) flex-col gap-5">
    {#if tools.isSigning}
      <SignaturePad {tools} />
    {:else if tools.isPickingSticker}
      <StickerPicker onchoose={(emoji) => tools.addSticker(emoji)} onpicture={(id) => tools.addPicture(id)} />
    {:else}
      {#if hint}
        <p class="text-xs opacity-70">{hint}</p>
      {/if}

      {#if isText && !isPlainSticker && selected}
        <textarea
          bind:this={input}
          class="w-full resize-none rounded-xl bg-gray-200 px-3 py-2 text-base dark:bg-white/10"
          rows="2"
          maxlength="500"
          aria-label={$t('editor_markup_text')}
          value={selected.text}
          oninput={({ currentTarget }) => tools.change({ text: currentTarget.value }, false)}
          onblur={() => tools.finishText()}></textarea>
        <div class="grid grid-cols-2 gap-2" role="group" aria-label={$t('editor_markup_font')}>
          {#each Object.values(MarkupFont) as font (font)}
            <button
              type="button"
              class="{tool} h-10"
              style="font: {markupFont(font, 15, 'inherit')}"
              aria-pressed={(selected.font ?? MarkupFont.Plain) === font}
              onclick={() => tools.change({ font })}
            >
              {$t(`editor_markup_font_${font}`)}
            </button>
          {/each}
        </div>
      {/if}

      {#if selected || drawing}
        {#if !isPlainSticker}
          <div class="flex flex-wrap gap-2.5" role="group" aria-label={$t('color')}>
            {#each colors as [name, value] (name)}
              <button
                type="button"
                class={swatch}
                style="background: {value}"
                aria-pressed={color === value}
                aria-label={$t(`editor_markup_${name}`)}
                onclick={() => tools.setColor(value)}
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
                oninput={({ currentTarget }) => tools.setColor(currentTarget.value, false)}
                onchange={({ currentTarget }) => tools.setColor(currentTarget.value)}
              />
            </label>
          </div>
        {/if}

        {@render slider(
          isSized ? $t('editor_markup_size') : $t('editor_markup_thickness'),
          width,
          isSized ? TEXT_SIZE : { min: 1, max: 60 },
          '',
          setWidth,
        )}
        {@render slider($t('editor_markup_opacity'), opacity, { min: 10, max: 100 }, '%', setOpacity)}
      {/if}

      {#if selected}
        {#if FILLABLE.has(selected.kind) && !isPlainSticker}
          <Field label={isText ? $t('editor_markup_text_background') : $t('editor_markup_fill')}>
            <Switch checked={!!selected.filled} onCheckedChange={(filled) => tools.change({ filled })} />
          </Field>
        {/if}
        <HStack>
          <Button
            shape="round"
            size="small"
            color="secondary"
            variant="outline"
            leadingIcon={mdiTrashCanOutline}
            onclick={() => tools.removeSelected()}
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
                tools.removeSelected();
                tools.isSigning = true;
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
      {#each added as kind (kind)}
        <button
          type="button"
          class={tool}
          disabled={kind === MarkupKind.Magnifier && magnifier !== 'ready'}
          onclick={() => add(kind)}
        >
          <Icon icon={ADDED_ICONS[kind]} size="22" />
          <span class="max-w-full truncate">{$t(`editor_markup_${kind}`)}</span>
        </button>
      {/each}
      <button type="button" class={tool} aria-pressed={tools.isPickingSticker} onclick={toggleStickers}>
        <Icon icon={mdiStickerEmoji} size="22" />
        <span class="max-w-full truncate">{$t('editor_markup_sticker')}</span>
      </button>
    </div>
    {#if magnifier === 'blocked'}
      <p class="mt-3 text-xs opacity-70">{$t('editor_markup_magnifier_unavailable')}</p>
    {/if}
  </section>

  {@render children?.()}
</div>
