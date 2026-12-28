<script lang="ts">
  import { clickOutside } from '#lib/actions/click-outside.ts';
  import ScopedSearchButton from '#lib/components/search/scoped-search-button.svelte';
  import {
    SCOPED_SUGGESTION_KINDS,
    matchScopedSuggestions,
    type ScopedSuggestion,
  } from '#lib/components/search/scoped-search.ts';
  import Portal from '#lib/elements/Portal.svelte';
  import { Icon } from '@immich/ui';
  import { mdiClose, mdiMagnify } from '@mdi/js';
  import { tick, untrack } from 'svelte';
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
    /**
    `page`: the phone form. No magnifier of its own (the host's floating bar opens it with `show()`); like the
    general search it takes the whole page, the field at the very top with a cross, the suggestions under it.
    */
    variant?: 'inline' | 'page';
  }

  let {
    placeholder,
    query = '',
    loadSuggestions,
    onSubmit,
    onPick,
    open = $bindable(false),
    variant = 'inline',
  }: Props = $props();
  const fullPage = $derived(variant === 'page');

  const listId = $props.id();
  let root = $state<HTMLElement>();
  let input = $state<HTMLInputElement>();
  let text = $state('');
  let all = $state<ScopedSuggestion[]>([]);
  let active = $state(-1);
  // Full page only: the part of the screen the keyboard leaves (iOS does not resize the layout viewport).
  let visible = $state<{ top: number; height: number }>();

  // The full page would be blank before the first letter: it offers the first few of each kind.
  const shown = $derived(matchScopedSuggestions(all, text, fullPage));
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

  /**
  Open the field. In the full page form the input is always in the page (hidden), so it is focused here, in the same
  call as the touch: iOS Safari only raises the keyboard for a focus given inside the touch's own handler.
  */
  export async function show() {
    text = query;
    active = -1;
    open = true;
    input?.focus();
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
    input?.blur();
    if (returnFocus) {
      await tick();
      // The full page form has no button of its own: the host's magnifier takes the focus back.
      (fullPage ? document : root)?.querySelector<HTMLElement>('[data-testid="scoped-search-button"]')?.focus();
    }
  }

  /**
  Full page form: the page lives with the keyboard. Once the keyboard goes, however it goes, the page closes. The
  check above the iPhone keyboard sends no key, only this: new text is searched, as Enter does. The cross and
  Escape close the page before the field loses the focus, so they never get here.
  */
  function onBlur(event: FocusEvent) {
    const stays = event.relatedTarget instanceof Node && root?.contains(event.relatedTarget);
    // Another app coming to the front blurs the window, not the field: the keyboard comes back with it.
    if (fullPage && open && !stays && document.activeElement !== input) {
      const typed = text.trim();
      void hide(false);
      if (typed && typed !== query) {
        void onSubmit(typed);
      }
    }
  }

  // Full page form only: fill the visual viewport, down to the keyboard.
  $effect(() => {
    const viewport = fullPage ? window.visualViewport : null;
    if (!viewport) {
      return;
    }
    let keyboard = 0;
    const update = () => {
      const before = keyboard;
      visible = { top: viewport.offsetTop, height: viewport.height };
      keyboard = Math.max(0, Math.round(window.innerHeight - viewport.height - viewport.offsetTop));
      // Android's Back lowers the keyboard and leaves the focus in the field.
      if (before > 0 && keyboard === 0 && untrack(() => open)) {
        void hide(false);
      }
    };
    update();
    // The visual viewport is not an element: neither observer can watch it.
    // eslint-disable-next-line unicorn/prefer-observer-apis
    viewport.addEventListener('resize', update);
    // eslint-disable-next-line unicorn/prefer-observer-apis
    viewport.addEventListener('scroll', update);
    return () => {
      viewport.removeEventListener('resize', update);
      viewport.removeEventListener('scroll', update);
    };
  });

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

{#snippet field()}
  <div
    class={fullPage
      ? 'flex h-14 shrink-0 items-center gap-3 border-b border-gray-200 ps-4 pe-2 dark:border-gray-700'
      : 'flex h-9 items-center gap-2 rounded-full bg-white/95 ps-3 pe-3 text-gray-700 ring-1 ring-black/10 focus-within:ring-2 focus-within:ring-primary dark:bg-immich-dark-gray dark:text-gray-200 dark:ring-white/10'}
  >
    <Icon icon={mdiMagnify} size="20" class="shrink-0 text-gray-500 dark:text-gray-400" aria-hidden="true" />
    <!-- 16 px in the full page form: below that iOS Safari zooms the page when the field is focused. -->
    <input
      bind:this={input}
      bind:value={text}
      type="text"
      role="combobox"
      class={fullPage
        ? 'min-w-0 flex-1 bg-transparent text-base outline-none placeholder:text-gray-500 dark:placeholder:text-gray-400'
        : 'min-w-0 flex-1 bg-transparent text-sm outline-none placeholder:text-gray-500 dark:placeholder:text-gray-400'}
      data-testid="scoped-search-input"
      {placeholder}
      aria-label={placeholder}
      aria-autocomplete="list"
      aria-expanded={open && shown.length > 0}
      aria-controls={listId}
      aria-activedescendant={active >= 0 ? optionId(active) : undefined}
      autocomplete="off"
      autocapitalize="none"
      enterkeyhint="search"
      spellcheck="false"
      tabindex={fullPage && !open ? -1 : undefined}
      oninput={() => (active = -1)}
      onkeydown={onKeydown}
      onblur={onBlur}
    />
    {#if fullPage}
      <button
        type="button"
        class="flex size-11 shrink-0 items-center justify-center rounded-full text-gray-500 hover:bg-gray-100 dark:text-gray-400 dark:hover:bg-gray-700"
        data-testid="scoped-search-close"
        aria-label={$t('close')}
        tabindex={open ? undefined : -1}
        onmousedown={(event) => event.preventDefault()}
        onclick={() => void hide(true)}
      >
        <Icon icon={mdiClose} size="24" />
      </button>
    {/if}
  </div>
{/snippet}

{#snippet suggestions()}
  <div
    id={listId}
    role="listbox"
    aria-label={placeholder}
    class={[
      fullPage
        ? 'min-h-0 flex-1 overflow-y-auto overscroll-contain py-2'
        : 'absolute inset-s-0 top-full z-50 mt-2 w-full overflow-hidden rounded-xl border border-gray-200/90 bg-white py-1 shadow-xl dark:border-gray-700/90 dark:bg-immich-dark-bg',
      shown.length === 0 && 'hidden',
    ]}
    data-testid="scoped-search-suggestions"
  >
    {#each groups as group (group.kind)}
      <div role="group" aria-label={$t(groupTitle[group.kind])}>
        <div
          class="{fullPage
            ? 'px-4'
            : 'px-3'} pt-2 pb-1 text-[11px] font-semibold tracking-wider text-gray-500 uppercase dark:text-gray-400"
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
            class={[
              'flex cursor-pointer items-center gap-3 hover:bg-primary/10 aria-selected:bg-primary/10',
              fullPage ? 'px-4 py-2.5 text-base' : 'px-3 py-2 text-sm',
            ]}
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
{/snippet}

{#if fullPage}
  <!-- On the body: the page's own bar at the top paints over anything the page holds. -->
  <Portal target="body">
    <!-- Always in the page, so the touch that opens it can focus the field (see `show`); hidden, and out of the
         tab order, until then. A press beside the field and the choices keeps the keyboard up. -->
    <div
      bind:this={root}
      role="dialog"
      aria-modal="true"
      aria-label={placeholder}
      tabindex="-1"
      class={[
        'fixed inset-0 z-50 bg-light text-gray-700 outline-none dark:text-gray-200',
        open ? 'opacity-100' : 'pointer-events-none opacity-0',
      ]}
      aria-hidden={!open}
      data-testid="scoped-search"
      data-variant="page"
      onmousedown={(event) => event.target !== input && event.preventDefault()}
    >
      <div
        class="flex flex-col pt-[env(safe-area-inset-top)]"
        style:height={visible ? `${visible.height}px` : '100%'}
        style:transform={visible?.top ? `translateY(${visible.top}px)` : undefined}
      >
        {@render field()}
        {#if open}
          {@render suggestions()}
        {/if}
      </div>
    </div>
  </Portal>
{:else}
  <div
    bind:this={root}
    class={open ? 'relative min-w-0 flex-1 md:w-96 md:flex-none' : 'shrink-0'}
    data-testid="scoped-search"
    {@attach clickOutside({ onOutclick: () => open && void hide(false) })}
  >
    {#if open}
      {@render field()}
      {@render suggestions()}
    {:else}
      <ScopedSearchButton onclick={show} />
    {/if}
  </div>
{/if}
