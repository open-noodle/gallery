<script lang="ts">
  import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
  import { t } from 'svelte-i18n';

  interface Props {
    selected?: string;
    onChange: (addedById: string | undefined) => void;
  }

  let { selected, onChange }: Props = $props();
</script>

{#if libraryPeopleManager.people.length > 1}
  <div class="px-4 pb-4" role="group" aria-label={$t('added_by')} data-testid="added-by-filter">
    <p class="pb-2 text-sm font-medium">{$t('added_by')}</p>
    <div class="flex flex-wrap gap-2">
      {#each libraryPeopleManager.people as person (person.id)}
        {const isSelected = $derived(person.id === selected)}
        <button
          type="button"
          class="max-w-full truncate rounded-lg border px-2.5 py-1.5 text-xs {isSelected
            ? 'border-immich-primary bg-immich-primary/10 text-immich-primary dark:border-immich-dark-primary dark:bg-immich-dark-primary/20 dark:text-immich-dark-primary'
            : 'border-gray-200 text-gray-500 dark:border-gray-700 dark:text-gray-400'}"
          aria-pressed={isSelected}
          onclick={() => onChange(isSelected ? undefined : person.id)}
        >
          {person.name}
        </button>
      {/each}
    </div>
  </div>
{/if}
