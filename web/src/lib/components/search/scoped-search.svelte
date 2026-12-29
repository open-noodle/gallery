<script lang="ts">
  import { clickOutside } from '#lib/actions/click-outside.ts';
  import ScopedSearchButton from '#lib/components/search/scoped-search-button.svelte';
  import {
    SCOPED_SUGGESTION_KINDS,
    matchScopedSuggestions,
    type ScopedSuggestion,
  } from '#lib/components/search/scoped-search.ts';
  import { Icon } from '@immich/ui';
  import { mdiMagnify } from '@mdi/js';
  import { tick } from 'svelte';
  import { t, type Translations } from 'svelte-i18n';

  /**
  The magnifier beside Years/Months/All, grown in place into a search field for THIS page.

  It knows nothing about the page: the host passes the placeholder that names the scope, the query already
  run, what to suggest, and what to do on Enter or on a pick. Ctrl+K and the nav bar stay the general search.
  */
  interface Props {
    /** Names the scope, e.g. `Search in "Summer trip"`; also the field's accessible name. */
    placeholder: string;
    /** The query the page already runs; the field starts with it. */
    query?: string;
    /** The page's own filter options. Called once per opening. */
    loadSuggestions: () => Promise<ScopedSuggestion[]>;
    /** May return the navigation it starts: focus goes back to the magnifier once the page has changed. */
    onSubmit: (text: string) => void | Promise<unknown>;
    onPick: (suggestion: ScopedSuggestion) => void;
    /** Whether the field is open; the host may widen its row while it is. */
    open?: boolean;
  }

  let { placeholder, query = '', loadSuggestions, onSubmit, onPick, open = $bindable(false) }: Props = $props();

  const listId = $props.id();
  let root = $state<HTMLElement>();
  let input = $state<HTMLInputElement>();
  let text = $state('');
  let all = $state<ScopedSuggestion[]>([]);
  let active = $state(-1);

  const shown = $derived(matchScopedSuggestions(all, text));
  const groups = $derived(
    SCOPED_SUGGESTION_KINDS.map((kind) => ({ kind, items: shown.filter((item) => item.kind === kind) })).filter(
      (group) => group.items.length > 0,
    ),
  );
  const groupTitle: Record<ScopedSuggestion['kind'], Translations> = {
    person: 'people',
    place: 'places',
    tag: 'tags',
  };
  const optionId = (index: number) => `${listId}-option-${index}`;

  async function show() {
    text = query;
    active = -1;
    open = true;
    await tick();
    input?.focus();
    input?.select();
    try {
      all = await loadSuggestions();
    } catch {
      // No suggestions is a fine state: Enter still searches the page.
      all = [];
    }
  }

  async function hide(returnFocus: boolean) {
    open = false;
    all = [];
    if (returnFocus) {
      await tick();
      root?.querySelector<HTMLElement>('[data-testid="scoped-search-button"]')?.focus();
    }
  }

  function pick(suggestion: ScopedSuggestion) {
    onPick(suggestion);
    void hide(true);
  }

  function onKeydown(event: KeyboardEvent) {
    switch (event.key) {
      case 'Escape': {
        // Close only the field: the page's own Escape would clear a search already run.
        event.preventDefault();
        event.stopPropagation();
        void hide(true);
        break;
      }
      case 'ArrowDown':
      case 'ArrowUp': {
        if (shown.length === 0) {
          return;
        }
        event.preventDefault();
        active = event.key === 'ArrowDown' ? (active + 1) % shown.length : active <= 0 ? shown.length - 1 : active - 1;
        break;
      }
      case 'Enter': {
        event.preventDefault();
        const highlighted = active === -1 ? undefined : shown[active];
        if (highlighted) {
          pick(highlighted);
        } else if (text.trim()) {
          void Promise.resolve(onSubmit(text.trim())).then(() => hide(true));
        }
        break;
      }
    }
  }
</script>

<div
  bind:this={root}
  class={open ? 'relative min-w-0 flex-1 md:w-96 md:flex-none' : 'shrink-0'}
  data-testid="scoped-search"
  {@attach clickOutside({ onOutclick: () => open && void hide(false) })}
>
  {#if open}
    <div
      class="flex h-9 items-center gap-2 rounded-full bg-white/95 ps-3 pe-3 text-gray-700 ring-1 ring-black/10 focus-within:ring-2 focus-within:ring-primary dark:bg-immich-dark-gray dark:text-gray-200 dark:ring-white/10"
    >
      <Icon icon={mdiMagnify} size="20" class="shrink-0 text-gray-500 dark:text-gray-400" aria-hidden="true" />
      <input
        bind:this={input}
        bind:value={text}
        type="text"
        role="combobox"
        class="min-w-0 flex-1 bg-transparent text-sm outline-none placeholder:text-gray-500 dark:placeholder:text-gray-400"
        data-testid="scoped-search-input"
        {placeholder}
        aria-label={placeholder}
        aria-autocomplete="list"
        aria-expanded={shown.length > 0}
        aria-controls={listId}
        aria-activedescendant={active >= 0 ? optionId(active) : undefined}
        autocomplete="off"
        spellcheck="false"
        oninput={() => (active = -1)}
        onkeydown={onKeydown}
      />
    </div>
    <div
      id={listId}
      role="listbox"
      aria-label={placeholder}
      class={[
        'absolute inset-s-0 top-full z-50 mt-2 w-full overflow-hidden rounded-xl border border-gray-200/90 bg-white py-1 shadow-xl dark:border-gray-700/90 dark:bg-immich-dark-bg',
        shown.length === 0 && 'hidden',
      ]}
      data-testid="scoped-search-suggestions"
    >
      {#each groups as group (group.kind)}
        <div role="group" aria-label={$t(groupTitle[group.kind])}>
          <div
            class="px-3 pt-2 pb-1 text-[11px] font-semibold tracking-wider text-gray-500 uppercase dark:text-gray-400"
            aria-hidden="true"
          >
            {$t(groupTitle[group.kind])}
          </div>
          {#each group.items as item (item.kind + item.id)}
            {const index = shown.indexOf(item)}
            <!-- Focus stays in the field (mousedown is cancelled); the keyboard drives the list from the input
                 through aria-activedescendant, so the options need no key handler of their own. -->
            <!-- svelte-ignore a11y_click_events_have_key_events -->
            <div
              id={optionId(index)}
              role="option"
              aria-selected={index === active}
              tabindex="-1"
              class="flex cursor-pointer items-center gap-3 px-3 py-2 text-sm hover:bg-primary/10 aria-selected:bg-primary/10"
              data-testid="scoped-search-option"
              onmousedown={(event) => event.preventDefault()}
              onclick={() => pick(item)}
              onmousemove={() => (active = index)}
            >
              {#if item.thumbnailUrl}
                <img src={item.thumbnailUrl} alt="" class="size-7 shrink-0 rounded-full object-cover" loading="lazy" />
              {/if}
              <span class="min-w-0 flex-1 truncate">{item.label}</span>
            </div>
          {/each}
        </div>
      {/each}
    </div>
    <span class="sr-only" role="status">
      {#if text.trim() && shown.length > 0}{$t('search_scope_suggestion_count', {
          values: { count: shown.length },
        })}{/if}
    </span>
  {:else}
    <ScopedSearchButton onclick={show} />
  {/if}
</div>
