<script lang="ts">
  import NavbarItem from '#lib/components/sidebar/sidebar-nav-item.svelte';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { mdiFamilyTree } from '@mdi/js';
  import { t } from 'svelte-i18n';
</script>

{#if featureFlagsManager.valueOrUndefined?.familyTrees}
  <NavbarItem title={$t('family_trees')} href={Route.familyTrees()} icon={mdiFamilyTree} />
{/if}
