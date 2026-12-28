<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiTune } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    // Whether any filter is active — shown as a dot on the button.
    active?: boolean;
    onExpand: () => void;
    // Overridable so a page can keep its own selector; the map's mobile drawer toggle is a
    // separate control from the desktop header toggle and the two are asserted on separately.
    testId?: string;
    // The phone's floating bar: the same round, shadowed look and height as the Years / Months / All pill.
    floating?: boolean;
  }

  let { active = false, onExpand, testId = 'filter-toggle-btn', floating = false }: Props = $props();
</script>

<button
  type="button"
  class={floating
    ? 'pointer-events-auto relative flex size-11 shrink-0 items-center justify-center rounded-full bg-white/95 text-gray-600 shadow-xl ring-1 ring-black/10 transition hover:bg-gray-100 hover:text-gray-900 dark:bg-immich-dark-gray dark:text-gray-300 dark:ring-white/10 dark:hover:bg-gray-700 dark:hover:text-white'
    : 'relative flex size-9 shrink-0 items-center justify-center rounded-lg text-gray-500 hover:bg-subtle dark:text-gray-400'}
  onclick={onExpand}
  data-testid={testId}
  aria-label={$t('filters')}
  title={$t('filters')}
>
  <Icon icon={mdiTune} size={floating ? '24' : '20'} />
  {#if active}
    <span
      class={[
        'absolute size-2 rounded-full border-[1.5px] bg-immich-primary dark:bg-immich-dark-primary',
        floating ? 'top-2 right-2 border-white dark:border-immich-dark-gray' : '-top-0.5 -right-0.5 border-light',
      ]}
    ></span>
  {/if}
</button>
