<script lang="ts">
  import { TooltipProvider } from '@immich/ui';
  import type { Snippet } from 'svelte';

  type Props = { leading?: Snippet; buttons?: Snippet; children?: Snippet };
  let { leading, buttons, children }: Props = $props();
</script>

<TooltipProvider>
  <div style="width:1200px">{@render leading?.()}{@render buttons?.()}</div>
  <div style="position:relative;width:1200px;height:700px">{@render children?.()}</div>
</TooltipProvider>
