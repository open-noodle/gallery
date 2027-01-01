<script lang="ts">
  import PeopleSearch from '#lib/components/faces-page/PeopleSearch.svelte';
  import { PEOPLE_PAGE_SIZE } from '#lib/constants.ts';
  import {
    collectionKey,
    createCollectionMutation,
    maxCollectionSize,
    maxCollections,
  } from '#lib/gallery/people/people-collections.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createInfiniteQuery } from '#lib/queries/client.ts';
  import { getAllPeoplePagesQuery } from '#lib/queries/person.query.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { appendUniqueById } from '#lib/utils/people-utils.ts';
  import { getPhotosPersonFilterId } from '#lib/utils/photos-filter-options.ts';
  import { PeopleListSortBy, type PersonResponseDto } from '@immich/sdk';
  import { Button, Field, HStack, Icon, Input, LoadingSpinner, Modal, ModalBody, ModalFooter } from '@immich/ui';
  import { mdiAccountMultipleOutline, mdiCheckCircle, mdiClose } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { SvelteMap } from 'svelte/reactivity';

  const { onClose }: { onClose: () => void } = $props();
  const query = createInfiniteQuery(() => ({
    ...getAllPeoplePagesQuery({
      withHidden: false,
      withSharedSpaces: true,
      size: PEOPLE_PAGE_SIZE,
      sortBy: PeopleListSortBy.PhotoCount,
    }),
    staleTime: 0,
  }));
  const update = createCollectionMutation();
  const selected = new SvelteMap<string, PersonResponseDto>();
  const collections = $derived(authManager.preferences.people.collections);
  let search = $state('');
  let matches = $state<PersonResponseDto[]>([]);
  let customName = $state<string>();
  const pages = $derived(query.data?.pages.flatMap((page) => page.people) ?? []);
  const people = $derived(appendUniqueById([], search ? matches : pages).filter((person) => !person.isHidden));
  const personIds = $derived([...selected.keys()]);
  const suggested = $derived(
    new Intl.ListFormat($locale).format([...selected.values()].map((person) => person.name || $t('no_name'))),
  );
  const name = $derived(customName ?? (suggested.length <= 100 ? suggested : ''));
  const key = $derived(collectionKey(personIds));
  const duplicate = $derived(collections?.some((item) => collectionKey(item.personIds) === key));
  const disabled = $derived(
    !name.trim() ||
      selected.size < 2 ||
      duplicate ||
      update.pending ||
      !collections ||
      collections.length >= maxCollections,
  );

  const toggle = (id: string, person: PersonResponseDto): void => {
    if (selected.has(id)) {
      selected.delete(id);
    } else if (selected.size < maxCollectionSize) {
      selected.set(id, person);
    }
  };

  const onSubmit = (): void => {
    if (!disabled && collections) {
      update.save([...collections, { name: name.trim(), personIds }], onClose);
    }
  };
</script>

<Modal title={$t('people_collection_create')} icon={mdiAccountMultipleOutline} size="small" {onClose}>
  <ModalBody>
    <div class="flex flex-col gap-3">
      <p class="text-sm">{$t('people_collection_hint')}</p>
      <Field label={$t('people_collection_name')}>
        <Input value={name} oninput={(event) => (customName = event.currentTarget.value)} maxlength={100} />
      </Field>
      {#if selected.size > 0}
        <div class="flex max-h-24 flex-wrap gap-1 overflow-y-auto">
          {#each selected as [id, person] (id)}
            <button
              type="button"
              class="flex max-w-full items-center gap-1 rounded-full bg-primary/10 px-2 py-1 text-sm text-primary"
              aria-label={`${$t('remove')} ${person.name || $t('no_name')}`}
              onclick={() => selected.delete(id)}
            >
              <img class="size-5 rounded-full object-cover" alt="" src={getGlobalPersonThumbnailUrl(person)} />
              <span class="truncate">{person.name || $t('no_name')}</span>
              <Icon icon={mdiClose} size="14" />
            </button>
          {/each}
        </div>
      {/if}
      {#if duplicate}
        <p class="text-sm text-danger" role="alert">{$t('people_collection_duplicate')}</p>
      {/if}
      <PeopleSearch
        type="searchBar"
        placeholder={$t('search_people')}
        withSharedSpaces
        bind:searchName={search}
        bind:searchedPeopleLocal={matches}
      />
      <div class="max-h-72 immich-scrollbar overflow-y-auto p-1">
        {#if !search && query.isPending}
          <div class="flex justify-center p-4"><LoadingSpinner /></div>
        {:else}
          <div class="grid grid-cols-3 gap-2 sm:grid-cols-4">
            {#each people as person (person.id)}
              {const id = $derived(getPhotosPersonFilterId(person))}
              {const active = $derived(selected.has(id))}
              <button
                type="button"
                aria-pressed={active}
                disabled={!active && selected.size >= maxCollectionSize}
                onclick={() => toggle(id, person)}
                class="flex min-w-0 flex-col items-center gap-1 rounded-xl p-2 hover:bg-subtle disabled:opacity-50 aria-pressed:bg-primary/10 aria-pressed:ring-2 aria-pressed:ring-primary"
              >
                <span class="relative">
                  <img
                    class="size-16 rounded-full object-cover"
                    alt=""
                    loading="lazy"
                    src={getGlobalPersonThumbnailUrl(person)}
                  />
                  {#if active}
                    <span class="absolute right-0 bottom-0 rounded-full bg-white text-immich-primary">
                      <Icon icon={mdiCheckCircle} size="20" />
                    </span>
                  {/if}
                </span>
                <span class="w-full truncate text-sm">{person.name || $t('no_name')}</span>
              </button>
            {/each}
          </div>
          {#if !search && query.isError}
            <button
              type="button"
              class="w-full py-3 text-primary"
              onclick={() => (query.isFetchNextPageError ? query.fetchNextPage() : query.refetch())}
            >
              {$t('retry')}
            </button>
          {:else if !search && query.hasNextPage}
            <button
              type="button"
              class="w-full py-3 text-primary"
              disabled={query.isFetchingNextPage}
              onclick={() => query.fetchNextPage()}
            >
              {$t('load_more')}
            </button>
          {:else if people.length === 0}
            <p class="py-4 text-center text-sm">{$t('no_people_found')}</p>
          {/if}
        {/if}
      </div>
    </div>
  </ModalBody>
  <ModalFooter>
    <HStack fullWidth>
      <Button shape="round" color="secondary" fullWidth disabled={update.pending} onclick={onClose}>
        {$t('cancel')}
      </Button>
      <Button shape="round" fullWidth {disabled} loading={update.pending} onclick={onSubmit}>{$t('save')}</Button>
    </HStack>
  </ModalFooter>
</Modal>
