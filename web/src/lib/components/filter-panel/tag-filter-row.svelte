<script lang="ts">
  import { clampOverflow } from '#lib/actions/clamp-overflow.ts';
  import { Icon, Tooltip } from '@immich/ui';
  import { mdiChevronDown, mdiChevronRight } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    id: string;
    name: string;
    checked: boolean;
    /** Orphaned selections render faded — selected, but absent from the current suggestions. */
    dimmed?: boolean;
    onToggle: (id: string) => void;
    /**
    In the tree (#891, specs/2026-12-26-parent-tags-in-filters-design.md): `closed` / `open` draw a chevron that calls
    `onChevron`, `none` keeps its place so siblings line up. Unset: the flat list, as before the tree.
    */
    chevron?: 'closed' | 'open' | 'none';
    onChevron?: () => void;
    /** Levels above this one, 12px each. */
    depth?: number;
    /** Tags below a closed level. */
    inside?: number;
    /** The levels above, under the name: shown while searching, where rows lose their place in the tree. */
    detail?: string;
  }

  let { id, name, checked, dimmed = false, onToggle, chevron, onChevron, depth = 0, inside, detail }: Props = $props();

  let inTree = $derived(chevron !== undefined);

  let isOverflowing = $state(false);

  // The tooltip trigger supplies its own onclick, so we compose rather than replace it: this
  // component must not assume provider-level configuration it does not own. Today that handler is
  // inert because @immich/ui's shared TooltipProvider sets disableCloseOnTriggerClick app-wide —
  // but that is not this component's to rely on, so both handlers still run.
  function handleClick(triggerProps: Record<string, unknown>, event: MouseEvent) {
    (triggerProps.onclick as ((event: MouseEvent) => void) | undefined)?.(event);
    onToggle(id);
  }

  // When isOverflowing flips, @immich/ui's Tooltip below switches its `{#if text}` branch, which
  // destroys and recreates this button (see Tooltip.svelte in @immich/ui). Every clipped row
  // therefore mounts twice on first render (bare branch, then Tooltip.Root branch), and a
  // mid-session flip (window narrowed, a webfont finishing load) while that row holds keyboard
  // focus sends focus to <body>, since the focused element is destroyed. This is inherent to the
  // Tooltip's conditional rendering, not something this component can fix — out of scope here.
</script>

{#snippet label()}
  <span
    class="line-clamp-2 flex-1 text-left wrap-break-word"
    use:clampOverflow={{ onChange: (overflowing) => (isOverflowing = overflowing), key: `${name}|${checked}` }}
  >
    {name}
  </span>
{/snippet}

<div class="flex items-center" style:padding-inline-start={depth ? `${depth * 12}px` : undefined}>
  {#if chevron === 'none'}
    <span class="size-5 shrink-0" aria-hidden="true"></span>
  {:else if chevron}
    <button
      type="button"
      class="flex size-5 shrink-0 items-center justify-center rounded-sm text-gray-500 hover:bg-subtle dark:text-gray-300"
      aria-label={chevron === 'open' ? $t('collapse') : $t('expand')}
      aria-expanded={chevron === 'open'}
      onclick={() => onChevron?.()}
      data-testid="tags-chevron-{id}"
    >
      <Icon icon={chevron === 'open' ? mdiChevronDown : mdiChevronRight} size="16" />
    </button>
  {/if}
  <div class="min-w-0 flex-1">
    <Tooltip text={isOverflowing ? name : undefined}>
      {#snippet child({ props })}
        <button
          {...props}
          type="button"
          class="flex items-center gap-2 rounded-lg py-1.5 text-sm hover:bg-subtle {inTree
            ? '-me-2 w-[calc(100%+0.5rem)] ps-1 pe-2'
            : '-mx-2 w-[calc(100%+1rem)] px-2'} {checked ? 'font-medium' : 'text-gray-500 dark:text-gray-300'} {dimmed
            ? 'opacity-50'
            : ''}"
          onclick={(event) => handleClick(props, event)}
          aria-pressed={checked}
          data-testid="tags-item-{id}"
        >
          <div
            class="flex size-4 shrink-0 items-center justify-center rounded-sm {checked
              ? 'bg-immich-primary dark:bg-immich-dark-primary'
              : 'border border-gray-300 dark:border-gray-600'}"
          >
            {#if checked}
              <svg viewBox="0 0 24 24" class="size-3 text-white dark:text-black">
                <path fill="currentColor" d="M21,7L9,19L3.5,13.5L4.91,12.09L9,16.17L19.59,5.59L21,7Z" />
              </svg>
            {/if}
          </div>

          <!-- wrap-break-word is required, not cosmetic: without it an unbreakable token (a tag name
           with no space or hyphen to break on, e.g. Bilder_Nordlichter_Originalbilder_DMY) overflows
           horizontally, gets clipped by the panel, and clampOverflow reports a false "fits" — so the
           row loses its tooltip too. Note the singular `word`: Tailwind v4 renamed v3's
           `break-words`, and emits nothing at all for a name it does not recognise, so a misspelling
           here fails silently. R14 compiles this label's classes to catch exactly that. -->
          <!-- key includes `checked`, not just `name`: selecting a row flips its class from
           `text-gray-500 dark:text-gray-300` (font-weight 400) to `font-medium` (500), which changes
           the label's text metrics without changing its border box — so ResizeObserver never fires
           for this — and without `checked` here the action's update() never re-measures either. -->
          {#if detail}
            <span class="flex min-w-0 flex-1 flex-col">
              {@render label()}
              <span
                class="truncate text-left text-xs font-normal text-gray-400 dark:text-gray-500"
                data-testid="tags-path-{id}"
              >
                {detail}
              </span>
            </span>
          {:else}
            {@render label()}
          {/if}
          {#if inside}
            <span class="shrink-0 text-xs font-normal text-gray-400 dark:text-gray-500" data-testid="tags-inside-{id}">
              {$t('filter_tags_inside', { values: { count: inside } })}
            </span>
          {/if}
        </button>
      {/snippet}
    </Tooltip>
  </div>
</div>
