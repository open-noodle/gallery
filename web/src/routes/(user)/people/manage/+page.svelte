<script lang="ts">
  import type {
    VisibilityChange,
    VisibilityPerson,
    VisibilitySaveResult,
  } from '#lib/components/people/people-types.ts';
  import PeopleVisibilityModal from '#lib/components/people/people-visibility-modal.svelte';
  import { peopleSortManager } from '#lib/gallery/managers/people-sort-manager.svelte.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { getAllPeoplePagesQuery, updateCachedPerson } from '#lib/queries/person.query.ts';
  import { getPeopleThumbnailUrl } from '#lib/utils.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { updatePeople } from '@immich/sdk';
  import { createInfiniteQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  const query = createInfiniteQuery(
    () => getAllPeoplePagesQuery({ withHidden: true }),
    () => queryClient,
  );
  const people = $derived(query.data?.pages.flatMap((page) => page.people) ?? []);
  const totalPeopleCount = $derived(query.data?.pages[0].total ?? 0);
  let sortedPeople = $derived(peopleSortManager.sort(people));

  const visibilityPeople: VisibilityPerson[] = $derived(
    sortedPeople.map((person) => ({
      id: person.id,
      displayName: person.name ?? '',
      thumbnailUrl: getPeopleThumbnailUrl(person),
      isHidden: person.isHidden,
      type: person.type,
      species: person.species,
    })),
  );

  const saveVisibilityChanges = async (changes: VisibilityChange[]): Promise<VisibilitySaveResult> => {
    const results = await updatePeople({ peopleUpdateDto: { people: changes } });
    const successCount = results.filter(({ success }) => success).length;
    return { successCount, failCount: results.length - successCount };
  };

  const handleUpdate = (updatedVisibilityPeople: VisibilityPerson[]) => {
    const hiddenById = new Map(updatedVisibilityPeople.map((person) => [person.id, person.isHidden]));
    for (const [id, isHidden] of hiddenById) {
      updateCachedPerson(id, (person) => ({ ...person, isHidden }));
    }
  };

  const loadNextPage = async () => {
    if (query.isFetchingNextPage || !query.hasNextPage) {
      return;
    }

    const { error } = await query.fetchNextPage();
    if (error) {
      handleError(error, $t('errors.failed_to_load_people'));
    }
  };
</script>

<PeopleVisibilityModal
  people={visibilityPeople}
  {totalPeopleCount}
  onClose={() => void goto('/people')}
  onUpdate={handleUpdate}
  hasMore={query.hasNextPage}
  loading={query.isFetchingNextPage}
  {loadNextPage}
  {saveVisibilityChanges}
/>
