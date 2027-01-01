<script lang="ts">
  import PeopleCollectionCover from '#lib/gallery/people/PeopleCollectionCover.svelte';
  import { collectionHref, collectionKey, createCollectionMutation } from '#lib/gallery/people/people-collections.ts';
  import { getPhotosPersonFilterId } from '#lib/utils/photos-filter-options.ts';
  import type { PeopleCollection, PersonResponseDto } from '@immich/sdk';
  import { Icon, modalManager } from '@immich/ui';
  import { mdiChevronDown, mdiChevronRight, mdiClose } from '@mdi/js';
  import { t } from 'svelte-i18n';

  const { people, collections }: { people: PersonResponseDto[]; collections: PeopleCollection[] } = $props();
  const byId = $derived(new Map(people.map((person) => [getPhotosPersonFilterId(person), person])));
  const update = createCollectionMutation();
  let expanded = $state(false);

  const remove = async (collection: PeopleCollection): Promise<void> => {
    const confirmed = await modalManager.showDialog({
      title: $t('people_collection_remove'),
      prompt: $t('people_collection_remove_prompt', { values: { name: collection.name } }),
      confirmText: $t('delete'),
    });
    if (confirmed) {
      const key = collectionKey(collection.personIds);
      update.save(collections.filter((item) => collectionKey(item.personIds) !== key));
    }
  };
</script>

<section class="mx-2.5 mt-2" aria-label={$t('people_collections')}>
  <h2 class="mb-3 text-xl font-semibold">
    {#if collections.length > 1}
      <button
        type="button"
        class="flex items-center gap-1 rounded-lg hover:text-primary"
        aria-expanded={expanded}
        title={expanded ? $t('collapse') : $t('expand')}
        onclick={() => (expanded = !expanded)}
      >
        {$t('people_collections')}
        <Icon icon={expanded ? mdiChevronDown : mdiChevronRight} size="22" class="text-muted rtl:-scale-x-100" />
      </button>
    {:else}
      {$t('people_collections')}
    {/if}
  </h2>
  <div
    class={[
      'grid gap-4',
      expanded && collections.length > 1
        ? 'grid-cols-[repeat(auto-fill,minmax(min(100%,18rem),1fr))]'
        : 'snap-x immich-scrollbar auto-cols-[min(100%,22rem)] grid-flow-col overflow-x-auto pb-1',
    ]}
  >
    {#each collections as collection (collectionKey(collection.personIds))}
      <div class="group relative min-w-0 snap-start">
        <a
          class="relative block aspect-4/3 overflow-hidden rounded-3xl bg-subtle outline-offset-[-3px]"
          href={collectionHref(collection.personIds)}
          title={collection.name}
        >
          <PeopleCollectionCover personIds={collection.personIds} {byId} />
          <span
            class="absolute inset-x-0 bottom-0 bg-linear-to-t from-black/75 to-transparent px-4 pt-12 pb-4 text-lg font-semibold text-white"
          >
            <span class="line-clamp-2 wrap-anywhere">{collection.name}</span>
          </span>
        </a>
        <button
          type="button"
          class="absolute inset-e-2 top-2 rounded-full bg-black/45 p-2 text-white backdrop-blur-sm transition-opacity group-focus-within:opacity-100 group-hover:opacity-100 hover:bg-black/70 pointer-fine:opacity-0"
          title={$t('people_collection_remove')}
          aria-label={$t('people_collection_remove')}
          disabled={update.pending}
          onclick={() => remove(collection)}
        >
          <Icon icon={mdiClose} size="20" />
        </button>
      </div>
    {/each}
  </div>
</section>
