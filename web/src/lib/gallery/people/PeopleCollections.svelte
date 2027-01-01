<script lang="ts">
  import PeopleCollectionModal from '#lib/gallery/people/PeopleCollectionModal.svelte';
  import {
    collectionHref,
    collectionKey,
    createCollectionMutation,
    maxCollections,
  } from '#lib/gallery/people/people-collections.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { getPhotosPersonFilterId } from '#lib/utils/photos-filter-options.ts';
  import type { PeopleCollection, PersonResponseDto } from '@immich/sdk';
  import { Icon, modalManager } from '@immich/ui';
  import { mdiAccountMultipleOutline, mdiClose, mdiPlus } from '@mdi/js';
  import { t } from 'svelte-i18n';

  const { people }: { people: PersonResponseDto[] } = $props();
  const collections = $derived(authManager.preferences.people.collections);
  const byId = $derived(new Map(people.map((person) => [getPhotosPersonFilterId(person), person])));
  const update = createCollectionMutation();

  const remove = async (collection: PeopleCollection): Promise<void> => {
    const confirmed = await modalManager.showDialog({
      title: $t('people_collection_remove'),
      prompt: $t('people_collection_remove_prompt', { values: { name: collection.name } }),
      confirmText: $t('delete'),
    });
    if (confirmed && collections) {
      const key = collectionKey(collection.personIds);
      update.save(collections.filter((item) => collectionKey(item.personIds) !== key));
    }
  };
</script>

{#if collections && (people.length > 0 || collections.length > 0)}
  <section class="mx-2 mb-4" aria-label={$t('people_collections')}>
    <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
      <h2 class="font-medium">{$t('people_collections')}</h2>
      {#if collections.length < maxCollections}
        <button
          type="button"
          class="flex items-center gap-1 rounded-full bg-primary/10 px-3 py-2 text-sm font-medium text-primary hover:bg-primary/20"
          disabled={update.pending}
          onclick={() => modalManager.show(PeopleCollectionModal, {})}
        >
          <Icon icon={mdiPlus} size="18" />
          {$t('people_collection_create')}
        </button>
      {/if}
    </div>
    {#if collections.length > 0}
      <div class="mt-2 flex immich-scrollbar gap-3 overflow-x-auto py-1">
        {#each collections as collection (collectionKey(collection.personIds))}
          <div class="flex max-w-full shrink-0 items-center rounded-2xl border border-subtle px-2">
            <a
              class="flex min-w-0 items-center gap-3 rounded-xl p-2 hover:bg-subtle"
              href={collectionHref(collection.personIds)}
            >
              <span class="flex shrink-0 -space-x-2">
                {#each collection.personIds.slice(0, 3) as id (id)}
                  {const person = $derived(byId.get(id))}
                  {#if person}
                    <img
                      class="size-9 rounded-full object-cover ring-2 ring-white dark:ring-black"
                      alt=""
                      loading="lazy"
                      src={getGlobalPersonThumbnailUrl(person)}
                    />
                  {:else}
                    <span
                      class="grid size-9 place-items-center rounded-full bg-subtle text-muted ring-2 ring-white dark:ring-black"
                    >
                      <Icon icon={mdiAccountMultipleOutline} size="20" />
                    </span>
                  {/if}
                {/each}
              </span>
              <span class="max-w-56 truncate text-sm font-medium" title={collection.name}>{collection.name}</span>
            </a>
            <button
              type="button"
              class="shrink-0 rounded-full p-2 text-muted hover:bg-subtle"
              title={$t('people_collection_remove')}
              aria-label={$t('people_collection_remove')}
              disabled={update.pending}
              onclick={() => remove(collection)}
            >
              <Icon icon={mdiClose} size="16" />
            </button>
          </div>
        {/each}
      </div>
    {/if}
  </section>
{/if}
