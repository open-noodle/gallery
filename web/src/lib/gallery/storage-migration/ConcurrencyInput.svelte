<script lang="ts">
  import { IconButton } from '@immich/ui';
  import { mdiMinus, mdiPlus } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    value: number;
    /** Names the input. The id with `-description` describes it. */
    labelId: string;
  };

  let { value = $bindable(), labelId }: Props = $props();

  // what the server accepts
  const min = 1;
  const max = 20;

  const clamp = (next: number) => Math.min(max, Math.max(min, Math.round(next)));

  const handleChange = (event: Event & { currentTarget: HTMLInputElement }) => {
    const next = event.currentTarget.valueAsNumber;
    value = Number.isNaN(next) ? value : clamp(next);
    // the value may not have changed, and then nothing would put it back into the field
    event.currentTarget.value = String(value);
  };
</script>

<div role="group" aria-labelledby={labelId} class="flex flex-none items-center gap-1.5">
  <IconButton
    icon={mdiMinus}
    shape="round"
    color="secondary"
    variant="outline"
    class="border-gray-200 bg-transparent dark:border-gray-700"
    aria-label={$t('admin.storage_migration_parallel_fewer')}
    disabled={value <= min}
    onclick={() => (value = clamp(value - 1))}
  />
  <input
    type="number"
    {min}
    {max}
    {value}
    onchange={handleChange}
    aria-labelledby={labelId}
    aria-describedby="{labelId}-description"
    class="h-10 w-14 [appearance:textfield] rounded-lg bg-gray-100 text-center text-[15px] font-medium tabular-nums ring-1 ring-gray-200 outline-none ring-inset focus:ring-primary dark:bg-gray-800 dark:ring-gray-700 dark:focus:ring-primary [&::-webkit-inner-spin-button]:appearance-none"
  />
  <IconButton
    icon={mdiPlus}
    shape="round"
    color="secondary"
    variant="outline"
    class="border-gray-200 bg-transparent dark:border-gray-700"
    aria-label={$t('admin.storage_migration_parallel_more')}
    disabled={value >= max}
    onclick={() => (value = clamp(value + 1))}
  />
</div>
