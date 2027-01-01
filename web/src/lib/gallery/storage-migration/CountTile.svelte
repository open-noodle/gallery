<script lang="ts">
  import StatusChip from '#lib/gallery/storage-migration/StatusChip.svelte';
  import { Icon } from '@immich/ui';

  type Props = {
    icon: string;
    label: string;
    /** The large figure, or a word in its place. */
    value: string;
    unit?: string;
    description: string;
    /** Marks this tile as the place where something happens now. */
    chip?: string;
    /** `quiet` for a place with nothing in it, `off` for one that is not there. */
    look?: 'normal' | 'quiet' | 'off';
  };

  const { icon, label, value, unit, description, chip, look = 'normal' }: Props = $props();
</script>

<div
  class={[
    'flex min-w-0 flex-col gap-3.5 rounded-2xl border px-5.5 py-5 md:flex-1',
    look === 'off'
      ? 'border-dashed border-gray-300 bg-gray-50 dark:border-gray-600 dark:bg-transparent'
      : ['bg-white shadow-sm dark:bg-gray-900', chip ? 'border-primary-200' : 'border-gray-200 dark:border-gray-700'],
  ]}
>
  <div class="flex flex-wrap items-center gap-x-3 gap-y-2">
    <span
      class={[
        'flex size-11 flex-none items-center justify-center rounded-lg',
        look === 'normal' ? 'bg-primary-50 text-primary dark:bg-primary/15' : 'bg-gray-100 text-muted dark:bg-gray-800',
      ]}
    >
      <Icon {icon} size="24" aria-hidden />
    </span>
    <span class="text-[15px]/[22px] font-semibold">{label}</span>
    {#if chip}
      <span class="ms-auto"><StatusChip label={chip} /></span>
    {/if}
  </div>
  <div class="flex items-baseline gap-2">
    <span
      class={[
        'font-display text-[34px]/[38px] font-semibold tracking-[-0.02em] tabular-nums',
        look !== 'normal' && 'text-muted',
      ]}
    >
      {value}
    </span>
    {#if unit}
      <span class="text-sm text-muted">{unit}</span>
    {/if}
  </div>
  <span class="text-[13px]/[19px] text-muted">{description}</span>
</div>
