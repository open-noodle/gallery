<script lang="ts">
  import type { AssetAspectClass } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiImageMultipleOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { ASPECT_CLASSES, ASPECT_CLASS_ICONS, ASPECT_CLASS_LABEL_KEYS } from './aspect-class';

  interface Props {
    selected: AssetAspectClass[];
    /** Classes present in the current set. `undefined` while unknown: every row stays clickable. */
    available?: AssetAspectClass[];
    onChange: (selected: AssetAspectClass[]) => void;
  }

  let { selected, available, onChange }: Props = $props();

  // Same row look as albums-filter.svelte.
  const activeClass =
    'border-immich-primary bg-immich-primary/10 text-immich-primary dark:border-immich-dark-primary dark:bg-immich-dark-primary/20 dark:text-immich-dark-primary';
  const inactiveClass = 'border-gray-200 text-gray-500 dark:border-gray-700 dark:text-gray-400';

  let selectedSet = $derived(new Set(selected));

  function toggle(value: AssetAspectClass) {
    const next = selectedSet.has(value) ? selected.filter((item) => item !== value) : [...selected, value];
    // Table order, so the URL and the chips do not depend on click order.
    onChange(ASPECT_CLASSES.filter((item) => next.includes(item)));
  }
</script>

<div class="flex flex-col gap-1.5" role="group" aria-label={$t('filter_aspect_ratio')} data-testid="aspect-filter">
  <button
    type="button"
    class="flex w-full items-center gap-2 rounded-lg border px-2.5 py-1.5 text-xs {selected.length === 0
      ? activeClass
      : inactiveClass}"
    aria-pressed={selected.length === 0}
    onclick={() => onChange([])}
    data-testid="aspect-all"
  >
    <Icon icon={mdiImageMultipleOutline} size="16" />
    {$t('all')}
  </button>
  {#each ASPECT_CLASSES as value (value)}
    {const isActive = $derived(selectedSet.has(value))}
    {const isAbsent = $derived(available !== undefined && !available.includes(value))}
    <!-- An absent class is greyed and not clickable. A selected one that became absent keeps the
         active style, dimmed like the orphaned media type, and stays clickable so it can be cleared. -->
    <button
      type="button"
      class="flex w-full items-center gap-2 rounded-lg border px-2.5 py-1.5 text-xs {isActive
        ? activeClass
        : inactiveClass} {isAbsent ? 'opacity-50' : ''} {isAbsent && !isActive ? 'cursor-not-allowed' : ''}"
      aria-pressed={isActive}
      disabled={isAbsent && !isActive}
      onclick={() => toggle(value)}
      data-testid="aspect-{value}"
    >
      <Icon icon={ASPECT_CLASS_ICONS[value]} size="16" />
      {$t(ASPECT_CLASS_LABEL_KEYS[value])}
    </button>
  {/each}
</div>
