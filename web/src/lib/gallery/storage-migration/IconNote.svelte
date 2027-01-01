<script lang="ts">
  import { Icon } from '@immich/ui';
  import type { Snippet } from 'svelte';

  type Props = {
    icon: string;
    children: Snippet;
  };

  const { icon, children }: Props = $props();
</script>

<p class="flex items-start gap-2.5 text-[13px]/5 text-pretty text-muted">
  <Icon {icon} size="18" class="mt-px flex-none" aria-hidden />
  <span>{@render children()}</span>
</p>
