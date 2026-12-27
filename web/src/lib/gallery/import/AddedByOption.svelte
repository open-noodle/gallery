<script lang="ts">
  import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { Select } from '@immich/ui';
  import { t } from 'svelte-i18n';

  const { people, loginId } = $derived(libraryPeopleManager);
</script>

{#if people.length > 1}
  <div class="flex items-center justify-between gap-4 text-sm" data-testid="import-added-by">
    <span>{$t('added_by')}</span>
    <Select
      size="small"
      class="w-44"
      options={people.map(({ id, name }) => ({ value: id, label: name ?? '' }))}
      bind:value={() => manager.options.addedById ?? loginId ?? '', (value) => (manager.options.addedById = value)}
    />
  </div>
{/if}
