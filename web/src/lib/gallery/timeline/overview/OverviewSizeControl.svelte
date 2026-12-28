<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiViewAgenda, mdiViewComfy } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import type { OverviewGrouping } from './overview-layout';
  import { overviewSize } from './overview-size.svelte';

  interface Props {
    grouping: OverviewGrouping;
    /** `toolbar` fits itself to the toolbar's width; `floating` is the phone's, beside the grouping pill. */
    variant?: 'toolbar' | 'floating';
    /** Other things share the toolbar's end, such as "Add all": the slider needs a wider one. */
    crowded?: boolean;
    disabled?: boolean;
  }

  let { grouping, variant = 'toolbar', crowded = false, disabled = false }: Props = $props();

  const columns = $derived(overviewSize.columns(grouping));
  const most = $derived(overviewSize.most);
  const perRow = $derived($t('timeline_cards_per_row', { values: { count: columns } }));

  const buttonClass =
    'flex size-8 shrink-0 items-center justify-center rounded-full transition hover:bg-gray-100 hover:text-gray-900 disabled:pointer-events-none disabled:opacity-35 dark:hover:bg-gray-700 dark:hover:text-white';
</script>

{#snippet step(label: string, icon: string, to: number)}
  <button
    type="button"
    class={buttonClass}
    aria-label={label}
    title={label}
    data-testid={to > columns ? 'overview-size-smaller' : 'overview-size-larger'}
    disabled={disabled || to < 1 || to > most}
    onclick={() => overviewSize.set(grouping, to)}
  >
    <Icon {icon} size="18" />
  </button>
{/snippet}

{#if !overviewSize.isFiltered}
  <div
    class={[
      'items-center gap-1 text-gray-600 dark:text-gray-300',
      variant === 'floating'
        ? 'flex rounded-full bg-white/95 p-1 shadow-xl ring-1 ring-black/10 dark:bg-immich-dark-gray dark:ring-white/10'
        : ['ms-auto hidden shrink-0', crowded ? 'md:@xl/toolbar:flex' : 'md:@md/toolbar:flex'],
    ]}
    role="group"
    aria-label={$t('timeline_cards_size')}
    data-testid="overview-size-control"
  >
    {@render step($t('timeline_cards_smaller'), mdiViewComfy, columns + 1)}
    {#if variant === 'toolbar'}
      <input
        type="range"
        class={[
          'hidden h-4 w-24 cursor-pointer accent-primary disabled:cursor-default',
          crowded ? '@6xl/toolbar:block' : '@3xl/toolbar:block',
        ]}
        min="1"
        max={most}
        step="1"
        value={most + 1 - columns}
        {disabled}
        aria-label={$t('timeline_cards_size')}
        aria-valuetext={perRow}
        title={perRow}
        data-testid="overview-size-slider"
        oninput={(event) => overviewSize.set(grouping, most + 1 - event.currentTarget.valueAsNumber)}
      />
    {/if}
    {@render step($t('timeline_cards_larger'), mdiViewAgenda, columns - 1)}
  </div>
{/if}
