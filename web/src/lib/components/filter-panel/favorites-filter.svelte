<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiHeart, mdiHeartMultiple, mdiHeartMultipleOutline, mdiHeartOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    selected?: boolean;
    /** With `selected === true`: the "Shared favorites" chip is the active one. */
    shared?: boolean;
    /** Offer the third chip (specs/2026-12-05-shared-favorites-design.md); an active one always shows. */
    showShared?: boolean;
    onToggle: (value: boolean | undefined, shared?: boolean) => void;
  }

  let { selected, shared = false, showShared = false, onToggle }: Props = $props();

  const sharedActive = $derived(selected === true && shared);
  const chips = $derived([
    { id: 'favorites-all', active: selected === undefined, label: $t('all'), value: undefined },
    {
      id: 'favorites-only',
      active: selected === true && !shared,
      label: $t('favorites'),
      value: true,
      icons: [mdiHeart, mdiHeartOutline],
    },
    ...(showShared || sharedActive
      ? [
          {
            id: 'favorites-shared',
            active: sharedActive,
            label: $t('filter_shared_favorites'),
            value: true,
            shared: true,
            icons: [mdiHeartMultiple, mdiHeartMultipleOutline],
          },
        ]
      : []),
  ]);
</script>

<div class="flex flex-wrap gap-1.5" data-testid="favorites-filter">
  {#each chips as chip (chip.id)}
    <button
      type="button"
      class="flex items-center gap-1 rounded-lg border px-2.5 py-1 text-xs {chip.active
        ? 'border-immich-primary bg-immich-primary/10 text-immich-primary dark:border-immich-dark-primary dark:bg-immich-dark-primary/20 dark:text-immich-dark-primary'
        : 'border-gray-200 text-gray-500 dark:border-gray-700 dark:text-gray-400'}"
      onclick={() => (chip.shared ? onToggle(chip.value, true) : onToggle(chip.value))}
      data-testid={chip.id}
    >
      {#if chip.icons}
        <Icon icon={chip.active ? chip.icons[0] : chip.icons[1]} size="14" />
      {/if}
      {chip.label}
    </button>
  {/each}
</div>
