<script lang="ts">
  import type { FamilyTreeMatchDto } from '@immich/sdk';
  import { Button } from '@immich/ui';
  import { t } from 'svelte-i18n';
  import type { NewPerson } from './plan.ts';

  type Props = {
    name: string;
    /** The same person in other trees this user can edit. */
    matches: FamilyTreeMatchDto[];
    /** Added on their own instead, when they were not found by name in the other tree. */
    fallback?: NewPerson;
    onChoose: (person: NewPerson) => void;
  };
  let { name, matches, fallback, onChoose }: Props = $props();
</script>

<h3 class="text-base font-medium">
  {$t('family_copy_title', { values: { name: name || $t('family_unnamed') } })}
</h3>
{#each matches as match (match.memberId)}
  <p class="mt-1 mb-3 text-sm text-gray-500 dark:text-gray-400">
    {$t('family_copy_also_in', { values: { tree: match.treeName } })}
  </p>
  <div class="mb-2 flex flex-col gap-2">
    {#each [false, true] as link (link)}
      <button
        type="button"
        class="rounded-2xl border border-gray-200 p-3 text-start hover:bg-subtle dark:border-gray-700"
        onclick={() =>
          onChoose({ type: 'copy', name: match.name, treeId: match.treeId, memberId: match.memberId, link })}
      >
        <span class="block text-sm font-medium">{link ? $t('family_link') : $t('family_copy')}</span>
        <span class="block text-xs text-gray-500 dark:text-gray-400">
          {link ? $t('family_link_description', { values: { tree: match.treeName } }) : $t('family_copy_description')}
        </span>
      </button>
    {/each}
  </div>
{/each}
{#if fallback}
  <Button
    size="small"
    shape="round"
    variant="ghost"
    color="secondary"
    fullWidth
    onclick={() => fallback && onChoose(fallback)}
  >
    {$t('family_add_separately')}
  </Button>
{/if}
