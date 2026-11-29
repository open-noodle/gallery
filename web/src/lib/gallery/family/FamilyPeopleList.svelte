<script lang="ts">
  import LoadingSpinner from '#lib/components/shared-components/LoadingSpinner.svelte';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { getFamilyTreePeople, type FamilyTreePersonResponseDto } from '@immich/sdk';
  import { Icon, IconButton, Input } from '@immich/ui';
  import { mdiAccountQuestionOutline, mdiDockLeft, mdiMagnify } from '@mdi/js';
  import { debounce } from 'lodash-es';
  import { onDestroy } from 'svelte';
  import { t } from 'svelte-i18n';
  import type { FamilyDrag } from './FamilyBoard.svelte';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import { newPersonOf } from './people.ts';
  import { newId } from './plan.ts';
  import { getProfileThumbnailUrl } from './urls.ts';

  type Props = {
    treeId: string;
    spaceId?: string;
    /** Changes whenever who is in the tree may have changed. */
    revision?: number;
    drag?: FamilyDrag & { x: number; y: number };
    onPick: (person: FamilyTreePersonResponseDto) => void;
    onPickUnnamed: () => void;
    onClose: () => void;
  };
  let { treeId, spaceId, revision, drag = $bindable(), onPick, onPickUnnamed, onClose }: Props = $props();

  let query = $state('');
  let people = $state.raw<FamilyTreePersonResponseDto[]>([]);
  let isLoading = $state(true);
  let request = 0;

  const load = async (text: string) => {
    const current = ++request;
    try {
      const found = await getFamilyTreePeople({ id: treeId, query: text.trim() || undefined, spaceId });
      if (current === request) {
        people = found;
      }
    } catch (error) {
      if (current === request) {
        handleError(error, $t('family_unable_to_load_people'));
      }
    } finally {
      if (current === request) {
        isLoading = false;
      }
    }
  };
  const loadSoon = debounce(load, 250);
  onDestroy(() => {
    loadSoon.cancel();
    request++;
  });
  $effect(() => {
    void revision;
    void load(query);
  });

  let press: { x: number; y: number; make: () => FamilyDrag } | undefined;
  let hasDragged = false;
  // On touch the list scrolls, so people are added with a tap there.
  const onpointerdown = (event: PointerEvent, make: () => FamilyDrag) => {
    hasDragged = false;
    if (event.button === 0 && event.pointerType !== 'touch') {
      press = { x: event.clientX, y: event.clientY, make };
    }
  };
  const onpointermove = (event: PointerEvent) => {
    if (press && !drag && Math.hypot(event.clientX - press.x, event.clientY - press.y) > 6) {
      hasDragged = true;
      drag = { ...press.make(), x: event.clientX, y: event.clientY };
      press = undefined;
    }
  };
  const onpointerup = () => (press = undefined);

  const dragPerson = (person: FamilyTreePersonResponseDto): FamilyDrag => ({
    placing: { memberId: newId(), name: person.name || $t('family_unnamed'), isNew: true },
    pictureUrl: getProfileThumbnailUrl(person.profile),
    person: newPersonOf(person),
  });
  const dragUnnamed = (): FamilyDrag => ({
    placing: { memberId: newId(), name: $t('family_someone_new'), isNew: true },
    isBlank: true,
  });
</script>

<svelte:window {onpointermove} {onpointerup} />

<section
  class="flex w-64 shrink-0 flex-col border-e border-gray-200 select-none max-md:hidden dark:border-gray-800"
  aria-label={$t('people')}
  data-testid="family-people-list"
>
  <div class="flex items-center justify-between ps-4 pe-2 pt-3">
    <h2 class="text-base font-medium">{$t('people')}</h2>
    <IconButton
      icon={mdiDockLeft}
      aria-label={$t('family_hide_people')}
      size="small"
      shape="round"
      variant="ghost"
      color="secondary"
      onclick={onClose}
    />
  </div>
  <div class="px-4 pt-1 pb-3">
    <Input
      placeholder={$t('search_people')}
      size="tiny"
      bind:value={query}
      leadingIcon={mdiMagnify}
      oninput={() => loadSoon(query)}
    />
  </div>
  <div class="immich-scrollbar min-h-0 flex-1 overflow-y-auto px-3 pb-4">
    <button
      type="button"
      class="mb-3 flex w-full cursor-grab items-center gap-3 rounded-2xl border border-dashed border-gray-300 p-2.5 text-start hover:bg-subtle dark:border-gray-700"
      data-testid="family-list-unnamed"
      onpointerdown={(event) => onpointerdown(event, dragUnnamed)}
      onclick={() => !hasDragged && onPickUnnamed()}
    >
      <span
        class="flex size-10 shrink-0 items-center justify-center rounded-full bg-gray-100 text-gray-500 dark:bg-gray-800"
      >
        <Icon icon={mdiAccountQuestionOutline} size="1.3rem" aria-hidden />
      </span>
      <span class="text-sm leading-tight font-medium">{$t('family_someone_without_photos')}</span>
    </button>

    {#if isLoading}
      <div class="flex justify-center py-6"><LoadingSpinner /></div>
    {:else if people.length === 0}
      <p class="px-2 py-4 text-sm text-gray-500 dark:text-gray-400">
        {query.trim() ? $t('family_no_one_by_name') : $t('family_everyone_is_in')}
      </p>
    {:else}
      <div class="grid grid-cols-3 gap-x-1 gap-y-3">
        {#each people as person (person.profile.type + person.profile.id)}
          <button
            type="button"
            title={person.name || $t('family_unnamed')}
            class="flex cursor-grab flex-col items-center gap-1 rounded-xl p-1 hover:bg-subtle"
            data-testid="family-list-person"
            onpointerdown={(event) => onpointerdown(event, () => dragPerson(person))}
            onclick={() => !hasDragged && onPick(person)}
          >
            <FamilyPortrait name={person.name} url={getProfileThumbnailUrl(person.profile)} class="size-16 text-lg" />
            <span
              class="line-clamp-2 w-full text-center text-xs leading-tight {person.name
                ? ''
                : 'text-gray-500 dark:text-gray-400'}">{person.name || $t('family_unnamed')}</span
            >
          </button>
        {/each}
      </div>
    {/if}
  </div>
</section>
