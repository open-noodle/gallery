<script lang="ts">
  import type { FamilyTreeSummaryResponseDto } from '@immich/sdk';
  import { Button, Icon } from '@immich/ui';
  import { mdiFamilyTree } from '@mdi/js';
  import type { Snippet } from 'svelte';
  import { t } from 'svelte-i18n';
  import FamilyTreeCard from './FamilyTreeCard.svelte';

  type Props = {
    trees: FamilyTreeSummaryResponseDto[];
    hrefOf: (id: string) => string;
    canCreate: boolean;
    onCreate: () => void;
    description: string;
    /** Beside "New tree" when there is none. */
    actions?: Snippet;
    /** Under each card. */
    footer?: Snippet<[FamilyTreeSummaryResponseDto]>;
  };
  let { trees, hrefOf, canCreate, onCreate, description, actions, footer }: Props = $props();
</script>

{#if trees.length === 0}
  <div class="flex min-h-[50vh] flex-col items-center justify-center px-4 text-center" data-testid="family-trees-empty">
    <Icon icon={mdiFamilyTree} size="4rem" class="text-gray-400" aria-hidden />
    <h2 class="mt-4 text-2xl font-semibold">{$t('family_no_trees')}</h2>
    <p class="mt-1 mb-5 max-w-sm text-sm text-gray-500 dark:text-gray-400">{description}</p>
    {#if canCreate}
      <div class="flex flex-wrap justify-center gap-2">
        <Button shape="round" onclick={onCreate}>{$t('family_new_tree')}</Button>
        {@render actions?.()}
      </div>
    {/if}
  </div>
{:else}
  <div class="grid grid-auto-fill-72 gap-y-4">
    {#each trees as tree (tree.id)}
      <div class="relative flex flex-col">
        <FamilyTreeCard {tree} href={hrefOf(tree.id)} />
        {@render footer?.(tree)}
      </div>
    {/each}
  </div>
{/if}
