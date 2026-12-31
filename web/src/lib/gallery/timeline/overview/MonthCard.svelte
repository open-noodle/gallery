<script lang="ts">
  import { lang } from '#lib/stores/preferences.store.ts';
  import { t } from 'svelte-i18n';
  import OverviewPhotoTile from './OverviewPhotoTile.svelte';
  import { SMALL_CARD, compactBoxes, compactCount, monthRow } from './overview-layout';
  import type { OverviewPeriod } from './overview-period';
  import { MOST_PICKS, pickPhotos, shadeColor, type OverviewPhoto } from './overview-picks';
  import { fits, monthNames, monthWithYear, periodName } from './overview-text';

  interface Props {
    period: OverviewPeriod;
    width: number;
    height: number;
    /** One month across the full width. */
    row?: boolean;
    disabled?: boolean;
    onOpen: (photo?: OverviewPhoto) => void;
  }

  let { period, width, height, row = false, disabled = false, onOpen }: Props = $props();

  const small = $derived(width < SMALL_CARD);
  const drawn = $derived.by(() => {
    const photos = period.photos ?? [];
    if (row) {
      const { boxes, capacity, glow } = monthRow(pickPhotos(photos, MOST_PICKS).length, width, height);
      const picked = pickPhotos(photos, capacity);
      return { picked, glow: glow && picked.length > 0, boxes: boxes(picked.length) };
    }
    const picked = pickPhotos(photos, compactCount(period.count, width));
    return { picked, glow: false, boxes: compactBoxes(picked.length, width, height) };
  });
  const shade = $derived(shadeColor(drawn.picked[0]));

  const inset = $derived(small ? 14 : 18);
  const textWidth = $derived((drawn.boxes[0]?.width ?? width) - 2 * inset);
  // All months of a view are named alike: short as soon as the longest name would not fit.
  const long = $derived(monthNames($lang, 'long').every((name) => fits(name, `700 ${small ? 21 : 28}px`, textWidth)));
  const title = $derived(
    row
      ? monthWithYear($lang, period.date)
      : [{ value: monthNames($lang, long ? 'long' : 'short')[(period.date.month ?? 1) - 1], light: false }],
  );
  const places = $derived.by(() => {
    if (small || period.places.length === 0) {
      return;
    }
    const both = period.places.join(' · ');
    return fits(both, '400 13px', textWidth) ? both : period.places[0];
  });
  const countLabel = $derived($t('timeline_overview_photo_count', { values: { count: period.count } }));
</script>

<div
  class="overview-card absolute inset-0 isolate overflow-hidden rounded-[22px] text-white"
  style:background={shade}
  data-testid="timeline-bucket-card"
>
  {#if drawn.glow}
    <div class="absolute inset-[-60px] blur-[38px] brightness-[0.62] saturate-125" data-testid="overview-glow">
      <OverviewPhotoTile photo={drawn.picked.at(-1)!} />
    </div>
  {/if}

  {#each drawn.picked as photo, index (photo.id)}
    <OverviewPhotoTile
      {photo}
      box={drawn.boxes[index]}
      large={drawn.boxes[index].width > 250}
      shade={index === 0 ? shade : undefined}
      melting={drawn.glow && index === drawn.picked.length - 1}
      {disabled}
      onOpen={small ? undefined : (photo) => onOpen(photo)}
    />
  {/each}

  <button
    type="button"
    class="absolute inset-0 z-2 rounded-[22px] -outline-offset-4 outline-white focus-visible:z-5 focus-visible:outline-2 disabled:cursor-default"
    aria-label={$t('timeline_overview_card_semantics', {
      values: {
        period: periodName($lang, 'month', period.date),
        countLabel,
        action: $t('timeline_overview_show_all_photos'),
      },
    })}
    data-testid="timeline-bucket-card-open"
    {disabled}
    onclick={() => onOpen()}
  ></button>

  <!-- Over the first photo, and opens the month rather than that photo. The button above is the one for the keyboard. -->
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
  <div
    class={['absolute z-4', { 'cursor-pointer': !disabled }]}
    style:left="{inset}px"
    style:bottom="{inset}px"
    style:max-width="{textWidth}px"
    onclick={() => !disabled && onOpen()}
  >
    <div
      class={['truncate font-bold tracking-tight', small ? 'text-[21px]/[1.2]' : 'text-[28px]/[1.2]']}
      data-testid="timeline-bucket-card-title"
    >
      {#each title as { value, light }, index (index)}<span class={{ 'font-medium opacity-75': light }}>
          {value}
        </span>{/each}
    </div>
    <div class="truncate text-[13px] font-medium opacity-90" data-testid="timeline-bucket-card-count">{countLabel}</div>
    {#if places}
      <div class="truncate text-[13px] opacity-70">{places}</div>
    {/if}
  </div>
</div>
