<script lang="ts">
  type Props = {
    tone?: 'primary' | 'green' | 'amber';
    label: string;
  };

  const { tone = 'primary', label }: Props = $props();

  const tones = {
    primary: { chip: 'bg-primary-50 text-primary-700 dark:bg-primary/15', dot: 'bg-primary' },
    green: { chip: 'bg-green-50 text-green-700 dark:bg-green-500/15 dark:text-green-300', dot: 'bg-green-500' },
    amber: { chip: 'bg-amber-50 text-amber-700 dark:bg-amber-500/15 dark:text-amber-300', dot: 'bg-amber-500' },
  };
</script>

<span
  class={[
    'inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold whitespace-nowrap',
    tones[tone].chip,
  ]}
>
  <span class={['size-1.5 rounded-full', tones[tone].dot]}></span>
  {label}
</span>
