<script lang="ts">
  import { Icon } from '@immich/ui';
  import type { Snippet } from 'svelte';

  type Props = { icon: string; color?: 'warning' | 'primary'; children: Snippet; actions?: Snippet };

  let { icon, color = 'warning', children, actions }: Props = $props();
</script>

<div
  role="status"
  class="flex items-start gap-3 rounded-2xl p-4 text-sm {color === 'warning' ? 'bg-warning/10' : 'bg-primary/10'}"
>
  <Icon {icon} size="20" class="mt-px shrink-0 {color === 'warning' ? 'text-warning' : 'text-primary'}" />
  <div class="min-w-0 flex-1 wrap-anywhere">{@render children()}</div>
  {@render actions?.()}
</div>
