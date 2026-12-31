<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiAccountQuestionOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    selected: boolean;
    /** Whether the current set has such photos. `undefined` from a server that does not know the filter. */
    available?: boolean;
    onChange: (selected: true | undefined) => void;
  }

  let { selected, available, onChange }: Props = $props();
</script>

<!-- Selected but no longer available stays, dimmed like an orphaned person, so it can be cleared. -->
{#if available || selected}
  <button
    type="button"
    class="mb-2 flex w-full items-center gap-2 rounded-lg border px-2.5 py-1.5 text-left text-xs {selected
      ? 'border-immich-primary bg-immich-primary/10 text-immich-primary dark:border-immich-dark-primary dark:bg-immich-dark-primary/20 dark:text-immich-dark-primary'
      : 'border-gray-200 text-gray-500 dark:border-gray-700 dark:text-gray-400'} {available === false
      ? 'opacity-50'
      : ''}"
    aria-pressed={selected}
    title={$t('filter_unidentified_people_hint')}
    onclick={() => onChange(selected ? undefined : true)}
    data-testid="people-unidentified"
  >
    <Icon icon={mdiAccountQuestionOutline} size="16" class="shrink-0" />
    {$t('filter_unidentified_people')}
  </button>
{/if}
