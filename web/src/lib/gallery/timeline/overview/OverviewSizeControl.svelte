<script lang="ts">
  import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';
  import { Icon } from '@immich/ui';
  import { mdiImageOutline, mdiViewAgenda, mdiViewComfy } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { photoSize } from '../photo-size.svelte';
  import { overviewSize } from './overview-size.svelte';

  interface Props {
    grouping: TimelineGrouping;
    /** `toolbar` fits itself to the toolbar's width; `floating` is the phone's, beside the grouping pill. */
    variant?: 'toolbar' | 'floating';
    /** Other things share the toolbar's end, such as "Add all": the slider needs a wider one. */
    crowded?: boolean;
    disabled?: boolean;
  }

  let { grouping, variant = 'toolbar', crowded = false, disabled = false }: Props = $props();

  const sizes = $derived(photoSize.largest + 1);
  // Both count down to the largest, 1: cards per row in Years and Months, sizes of a photo in All.
  const columns = $derived(grouping === 'day' ? sizes - photoSize.size : overviewSize.columns(grouping));
  const most = $derived(grouping === 'day' ? sizes : overviewSize.most);
  const set = (to: number) => (grouping === 'day' ? photoSize.set(sizes - to) : overviewSize.set(grouping, to));

  const labels = $derived(
    grouping === 'day'
      ? {
          size: $t('timeline_photos_size'),
          smaller: $t('timeline_photos_smaller'),
          larger: $t('timeline_photos_larger'),
          value: `${sizes + 1 - columns} / ${sizes}`,
        }
      : {
          size: $t('timeline_cards_size'),
          smaller: $t('timeline_cards_smaller'),
          larger: $t('timeline_cards_larger'),
          value: $t('timeline_cards_per_row', { values: { count: columns } }),
        },
  );
  // Filters need the room. In All the size matters as much with them, so it stays where the toolbar is wide.
  const isHidden = $derived(overviewSize.isFiltered && (grouping !== 'day' || variant === 'floating'));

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
    onclick={() => set(to)}
  >
    <Icon {icon} size="18" />
  </button>
{/snippet}

{#if !isHidden}
  <div
    class={[
      'items-center gap-1 text-gray-600 dark:text-gray-300',
      variant === 'floating'
        ? 'flex rounded-full bg-white/95 p-1 shadow-xl ring-1 ring-black/10 dark:bg-immich-dark-gray dark:ring-white/10'
        : [
            'ms-auto hidden shrink-0',
            overviewSize.isFiltered ? 'md:@4xl/toolbar:flex' : crowded ? 'md:@xl/toolbar:flex' : 'md:@md/toolbar:flex',
          ],
    ]}
    role="group"
    aria-label={labels.size}
    data-testid="overview-size-control"
  >
    {@render step(labels.smaller, mdiViewComfy, columns + 1)}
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
        aria-label={labels.size}
        aria-valuetext={labels.value}
        title={labels.value}
        data-testid="overview-size-slider"
        onkeydown={(event) => event.key.startsWith('Arrow') && event.stopPropagation()}
        oninput={(event) => set(most + 1 - event.currentTarget.valueAsNumber)}
      />
    {/if}
    {@render step(labels.larger, grouping === 'day' ? mdiImageOutline : mdiViewAgenda, columns - 1)}
  </div>
{/if}
