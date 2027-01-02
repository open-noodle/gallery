<script lang="ts">
  type Props = {
    name: string;
    title: string;
    description: string;
    checked: boolean;
    /** For a choice that deletes files. */
    danger?: boolean;
    onSelect: () => void;
  };

  const { name, title, description, checked, danger = false, onSelect }: Props = $props();

  const id = $props.id();
</script>

<label
  class={[
    'flex min-w-0 flex-[1_1_280px] cursor-pointer items-start gap-3 rounded-lg border px-4 py-3.5',
    checked
      ? danger
        ? 'border-danger-600 bg-danger-50 ring-1 ring-danger-600 ring-inset'
        : 'border-primary bg-primary-50 ring-1 ring-primary ring-inset'
      : 'border-gray-300 dark:border-gray-700',
  ]}
>
  <input
    type="radio"
    {name}
    {checked}
    onchange={onSelect}
    aria-labelledby="{id}-title"
    aria-describedby="{id}-description"
    class={['mt-px size-4.5 flex-none', danger ? 'accent-danger-600' : 'accent-primary']}
  />
  <span class="flex min-w-0 flex-col gap-0.5">
    <span id="{id}-title" class="text-sm font-semibold">{title}</span>
    <span id="{id}-description" class="text-[13px]/[19px] text-pretty text-muted">{description}</span>
  </span>
</label>
