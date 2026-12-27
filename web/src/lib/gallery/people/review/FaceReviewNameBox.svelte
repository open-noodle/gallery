<script lang="ts">
  import { searchOwnedPickerPeople } from '#lib/gallery/people/owned-picker-people.ts';
  import FaceReviewThumbnail from '#lib/gallery/people/review/FaceReviewThumbnail.svelte';
  import type { NewPerson } from '#lib/gallery/people/review/face-review-manager.svelte.ts';
  import { getPeopleThumbnailUrl } from '#lib/utils.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { normalizeSearchString } from '#lib/utils/string-utils.ts';
  import type { FaceReviewPersonDto, PersonResponseDto } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiAccountPlusOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    /** Offered before anything is typed. */
    suggestions: FaceReviewPersonDto[];
    /** People named in answers that are not saved yet. */
    newPeople: NewPerson[];
    onPerson: (person: { id: string; name: string }) => void;
    onNewPerson: (person: NewPerson) => void;
    onName: (name: string) => void;
    onCancel: () => void;
  }

  let { suggestions, newPeople, onPerson, onNewPerson, onName, onCancel }: Props = $props();

  type Option =
    | { kind: 'person'; name: string; person: Pick<PersonResponseDto, 'id' | 'name' | 'updatedAt'> }
    | { kind: 'new-person'; name: string; person: NewPerson }
    | { kind: 'create'; name: string };

  const MAX_RESULTS = 8;
  const SEARCH_DELAY_MS = 150;
  const uid = $props.id();

  let input = $state<HTMLInputElement>();
  let value = $state('');
  let open = $state(false);
  let results = $state.raw<PersonResponseDto[]>([]);
  /** The query `results` answers; Enter must not create a person before the search has had its say. */
  let searched = $state('');
  let chosenIndex = $state<number>();

  const name = $derived(value.trim());
  const query = $derived(normalizeSearchString(name));
  const isExact = (candidate: string) => normalizeSearchString(candidate.trim()) === query;

  const options = $derived.by((): Option[] => {
    if (!query) {
      return suggestions.map((person) => ({ kind: 'person', name: person.name, person }));
    }
    const fresh: Option[] = newPeople
      .filter((person) => normalizeSearchString(person.name).includes(query))
      .map((person) => ({ kind: 'new-person', name: person.name, person }));
    const known: Option[] = results
      .slice(0, MAX_RESULTS)
      .map((person) => ({ kind: 'person', name: person.name ?? '', person }));
    return [...fresh, ...known, { kind: 'create', name }];
  });

  // Enter picks somebody with exactly this name, and otherwise makes the new person that was typed.
  const defaultIndex = $derived.by(() => {
    if (!query) {
      return -1;
    }
    const exact = options.findIndex((option) => option.kind !== 'create' && isExact(option.name));
    return exact === -1 ? options.length - 1 : exact;
  });
  const activeIndex = $derived(chosenIndex ?? defaultIndex);

  $effect(() => {
    const searchName = name;
    chosenIndex = undefined;
    if (!searchName) {
      results = [];
      searched = '';
      return;
    }
    const controller = new AbortController();
    const timer = setTimeout(() => void search(searchName, controller.signal), SEARCH_DELAY_MS);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  });

  async function search(searchName: string, signal: AbortSignal) {
    try {
      const { people } = await searchOwnedPickerPeople(searchName, { signal });
      if (!signal.aborted) {
        results = people.filter((person) => person.name && person.type !== 'pet');
        searched = searchName;
      }
    } catch (error) {
      if (!signal.aborted) {
        handleError(error, $t('errors.cant_search_people'));
      }
    }
  }

  export function focus() {
    input?.focus();
  }

  function choose(option: Option | undefined) {
    if (!option) {
      return;
    }
    value = '';
    open = false;
    input?.blur();
    switch (option.kind) {
      case 'person': {
        onPerson({ id: option.person.id, name: option.name });
        break;
      }
      case 'new-person': {
        onNewPerson(option.person);
        break;
      }
      case 'create': {
        onName(option.name);
        break;
      }
    }
  }

  async function onEnter() {
    if (name && searched !== name && chosenIndex === undefined) {
      await search(name, new AbortController().signal);
    }
    choose(options[activeIndex]);
  }

  function onkeydown(event: KeyboardEvent) {
    if (event.isComposing) {
      return;
    }
    switch (event.key) {
      case 'ArrowDown':
      case 'ArrowUp': {
        if (options.length > 0) {
          open = true;
          const step = event.key === 'ArrowDown' ? 1 : -1;
          chosenIndex = (Math.max(activeIndex, step === 1 ? -1 : 0) + step + options.length) % options.length;
        }
        break;
      }
      case 'Enter': {
        void onEnter();
        break;
      }
      case 'Escape': {
        value = '';
        open = false;
        input?.blur();
        onCancel();
        break;
      }
      default: {
        return;
      }
    }
    event.preventDefault();
    event.stopPropagation();
  }
</script>

<div class="relative w-full">
  <input
    bind:this={input}
    bind:value
    type="text"
    role="combobox"
    aria-label={$t('face_review_name_placeholder')}
    aria-autocomplete="list"
    aria-expanded={open && options.length > 0}
    aria-controls="{uid}-list"
    aria-activedescendant={open && activeIndex >= 0 ? `${uid}-${activeIndex}` : undefined}
    autocomplete="off"
    autocapitalize="words"
    spellcheck="false"
    enterkeyhint="done"
    placeholder={$t('face_review_name_placeholder')}
    data-testid="face-review-name"
    class="h-12 w-full rounded-full border border-gray-300 bg-white px-5 text-base text-black outline-primary focus:outline-2 dark:border-gray-600 dark:bg-gray-900 dark:text-white"
    onfocus={() => (open = true)}
    onblur={() => (open = false)}
    oninput={() => (open = true)}
    {onkeydown}
  />
  <ul
    id="{uid}-list"
    role="listbox"
    aria-label={$t('people')}
    class={[
      'absolute inset-x-0 bottom-full z-10 mb-2 max-h-72 overflow-y-auto rounded-2xl border border-gray-200 bg-white p-1 shadow-xl lg:top-full lg:bottom-auto lg:mt-2 dark:border-gray-700 dark:bg-gray-900',
      (!open || options.length === 0) && 'hidden',
    ]}
  >
    {#each options as option, index (option.kind === 'person' ? option.person.id : `${option.kind}-${index}`)}
      <!-- the keyboard moves through the options from the input, as the combobox pattern asks -->
      <!-- svelte-ignore a11y_click_events_have_key_events -->
      <li
        id="{uid}-{index}"
        role="option"
        aria-selected={index === activeIndex}
        data-testid="face-review-option-{option.kind}"
        class={[
          'flex min-h-12 cursor-pointer items-center gap-3 rounded-xl px-3 py-1.5 hover:bg-gray-100 dark:hover:bg-gray-800',
          index === activeIndex && 'bg-primary/10',
        ]}
        onpointerdown={(event) => event.preventDefault()}
        onclick={() => choose(option)}
      >
        {#if option.kind === 'person'}
          <img
            src={getPeopleThumbnailUrl(option.person as PersonResponseDto)}
            alt=""
            class="size-9 rounded-full object-cover"
          />
          <span class="truncate">{option.name}</span>
        {:else if option.kind === 'new-person'}
          <div class="size-9 shrink-0 overflow-hidden rounded-full">
            <FaceReviewThumbnail face={option.person.question.faces[0]} />
          </div>
          <span class="truncate">{option.name}</span>
        {:else}
          <span class="flex size-9 shrink-0 items-center justify-center">
            <Icon icon={mdiAccountPlusOutline} size="24" />
          </span>
          <span class="truncate">{$t('face_review_new_person', { values: { name: option.name } })}</span>
        {/if}
      </li>
    {/each}
  </ul>
</div>
