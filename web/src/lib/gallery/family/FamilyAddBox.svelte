<script lang="ts">
  import {
    getFamilyTreeCandidates,
    getFamilyTreePeople,
    type FamilyTreeMatchDto,
    type FamilyTreePersonResponseDto,
  } from '@immich/sdk';
  import { Button, Input, Text } from '@immich/ui';
  import { debounce } from 'lodash-es';
  import { onDestroy, onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import { newPersonOf } from './people.ts';
  import type { NewPerson } from './plan.ts';
  import { getMemberPictureUrl, getProfileThumbnailUrl } from './urls.ts';

  type Props = {
    treeId: string;
    spaceId?: string;
    title: string;
    /** Only a name: for somebody without photos. */
    isNameOnly?: boolean;
    onAdd: (person: NewPerson) => void;
  };
  let { treeId, spaceId, title, isNameOnly = false, onAdd }: Props = $props();

  let query = $state('');
  let people = $state.raw<FamilyTreePersonResponseDto[]>([]);
  let others = $state.raw<FamilyTreeMatchDto[]>([]);
  /** Somebody who is also in another tree: copy them, or keep both in step. */
  let choosing = $state.raw<{ name: string; matches: FamilyTreeMatchDto[]; fallback?: NewPerson }>();
  let request = 0;

  const load = async (text: string) => {
    const current = ++request;
    const name = text.trim();
    const [foundPeople, foundOthers] = await Promise.all([
      getFamilyTreePeople({ id: treeId, query: name || undefined, spaceId }).catch(() => []),
      name ? getFamilyTreeCandidates({ id: treeId, query: name }).catch(() => []) : [],
    ]);
    if (current === request) {
      people = foundPeople.filter((person) => person.name).slice(0, 4);
      others = foundOthers.slice(0, 5);
    }
  };
  const loadSoon = debounce(load, 200);
  onMount(() => {
    if (!isNameOnly) {
      void load('');
    }
  });
  onDestroy(() => {
    loadSoon.cancel();
    request++;
  });

  const onsubmit = (event: SubmitEvent) => {
    event.preventDefault();
    const name = query.trim();
    if (name) {
      onAdd({ type: 'name', name });
    }
  };
  export const pickPerson = (person: FamilyTreePersonResponseDto) => {
    const asNew = newPersonOf(person);
    if (person.matches.length > 0) {
      choosing = { name: person.name, matches: person.matches, fallback: asNew };
    } else {
      onAdd(asNew);
    }
  };
  const choose = (match: FamilyTreeMatchDto, link: boolean) =>
    onAdd({ type: 'copy', name: match.name, treeId: match.treeId, memberId: match.memberId, link });
  const focusInput = (node: HTMLElement) => {
    node.querySelector('input')?.focus();
  };
</script>

{#if choosing}
  {const [match] = $derived(choosing.matches)}
  <h3 class="mb-1 text-base font-medium">
    {$t('family_copy_title', { values: { name: match.name || choosing.name || $t('family_unnamed') } })}
  </h3>
  <p class="mb-3 text-sm text-gray-500 dark:text-gray-400">
    {$t('family_copy_also_in', { values: { tree: match.treeName } })}
  </p>
  <div class="flex flex-col gap-2">
    <button
      type="button"
      class="rounded-2xl border border-gray-200 p-3 text-start hover:bg-subtle dark:border-gray-700"
      onclick={() => choose(match, false)}
    >
      <span class="block text-sm font-medium">{$t('family_copy')}</span>
      <span class="block text-xs text-gray-500 dark:text-gray-400">{$t('family_copy_description')}</span>
    </button>
    <button
      type="button"
      class="rounded-2xl border border-gray-200 p-3 text-start hover:bg-subtle dark:border-gray-700"
      onclick={() => choose(match, true)}
    >
      <span class="block text-sm font-medium">{$t('family_link')}</span>
      <span class="block text-xs text-gray-500 dark:text-gray-400">
        {$t('family_link_description', { values: { tree: match.treeName } })}
      </span>
    </button>
    {#if choosing.fallback}
      <Button
        size="small"
        shape="round"
        variant="ghost"
        color="secondary"
        onclick={() => choosing?.fallback && onAdd(choosing.fallback)}
      >
        {$t('family_add_separately')}
      </Button>
    {/if}
  </div>
{:else}
  <h3 class="mb-3 text-base font-medium">{title}</h3>
  <form {onsubmit} {@attach focusInput}>
    <Input
      placeholder={$t('family_type_a_name')}
      bind:value={query}
      size="small"
      maxlength={200}
      oninput={() => !isNameOnly && loadSoon(query)}
    />
    {#if !isNameOnly && people.length > 0}
      <Text size="small" color="muted" class="mt-3 mb-1">{$t('family_from_your_photos')}</Text>
      {#each people as person (person.profile.type + person.profile.id)}
        <button
          type="button"
          class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm font-medium hover:bg-subtle"
          onclick={() => pickPerson(person)}
        >
          <FamilyPortrait name={person.name} url={getProfileThumbnailUrl(person.profile)} class="size-9 text-xs" />
          <span class="truncate">{person.name}</span>
        </button>
      {/each}
    {/if}
    {#if !isNameOnly && others.length > 0}
      <Text size="small" color="muted" class="mt-3 mb-1">{$t('family_from_other_trees')}</Text>
      {#each others as other (other.memberId)}
        <button
          type="button"
          class="flex w-full items-center gap-3 rounded-xl p-2 text-start hover:bg-subtle"
          data-testid="family-candidate"
          onclick={() => (choosing = { name: other.name, matches: [other] })}
        >
          <FamilyPortrait
            name={other.name}
            url={getMemberPictureUrl(other.treeId, { ...other, id: other.memberId })}
            class="size-9 text-xs"
          />
          <span class="min-w-0">
            <span class="block truncate text-sm font-medium">{other.name}</span>
            <span class="block truncate text-xs text-gray-500 dark:text-gray-400">{other.treeName}</span>
          </span>
        </button>
      {/each}
    {/if}
    <Button type="submit" fullWidth size="small" shape="round" class="mt-3" disabled={!query.trim()}>
      {$t('family_add_without_photos')}
    </Button>
  </form>
{/if}
