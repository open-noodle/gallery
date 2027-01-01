<script lang="ts">
  import SearchBar from '#lib/elements/SearchBar.svelte';
  import { getProfilesQuery, type RuleScope } from '#lib/gallery/spaces/person-auto-add/rule.query.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { createUrl } from '#lib/utils.ts';
  import { getPeopleThumbnailPath, type SpacePersonProfileDto } from '@immich/sdk';
  import { Button, LoadingSpinner } from '@immich/ui';
  import { createInfiniteQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  interface Props {
    scope: RuleScope;
    revision: string | null;
    onPick: (person: SpacePersonProfileDto) => void;
  }

  let { scope, revision, onPick }: Props = $props();
  let name = $state('');
  let search = $state('');

  $effect(() => {
    const value = name.trim();
    const timer = setTimeout(() => (search = value), 250);
    return () => clearTimeout(timer);
  });

  const profiles = createInfiniteQuery(
    () => getProfilesQuery(scope, revision, search),
    () => queryClient,
  );
  const people = $derived(profiles.data?.pages.flatMap((page) => page.items) ?? []);
</script>

<h3 class="font-medium">{$t('select_person')}</h3>
<div>
  <SearchBar bind:name placeholder={$t('search_people')} showLoadingSpinner={profiles.isFetching} />
</div>
{#if profiles.isError}
  <Button onclick={() => profiles.refetch()}>{$t('retry')}</Button>
{:else if profiles.isPending || search !== name.trim()}
  <LoadingSpinner />
{:else if people.length === 0}
  <p class="text-center text-sm">{$t('no_people_found')}</p>
{:else}
  <div class="grid max-h-80 grid-cols-3 gap-3 overflow-y-auto p-1 sm:grid-cols-4">
    {#each people as person (person.personGroupId)}
      <button
        type="button"
        class="flex flex-col items-center gap-1 rounded-xl p-2 hover:bg-subtle"
        onclick={() => onPick(person)}
      >
        <img
          src={createUrl(getPeopleThumbnailPath(person.personGroupId))}
          alt=""
          class="aspect-square w-full max-w-24 rounded-full object-cover"
          loading="lazy"
        />
        <span class="line-clamp-2 text-sm wrap-anywhere">{person.name || $t('unknown')}</span>
      </button>
    {/each}
    {#if profiles.hasNextPage}
      <div class="col-span-full text-center">
        <Button size="small" variant="ghost" disabled={profiles.isFetching} onclick={() => profiles.fetchNextPage()}>
          {$t('load_more')}
        </Button>
      </div>
    {/if}
  </div>
{/if}
