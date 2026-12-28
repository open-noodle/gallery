<script lang="ts">
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { Icon } from '@immich/ui';
  import { mdiLock } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The thumbnail's "Private" badge, while unlocked, on a photo the bucket's `isPrivate` (or a mark made in this tab)
  says is private. Rendered by `Thumbnail.svelte`.
  */
  type Props = {
    asset: { id: string; isPrivate?: boolean };
  };

  let { asset }: Props = $props();

  // Pages without the top bar (an album, a person) have no lock ring to start it; once is enough, later calls do nothing.
  onMount(() => privateMode.load());

  const shown = $derived(privateMode.unlocked && privateMode.isPrivate(asset));
</script>

{#if shown}
  <div
    class="pointer-events-none absolute inset-e-2 bottom-2 z-2 flex items-center gap-1 rounded-full bg-black/60 px-2 py-0.5 text-xs font-medium text-white"
    data-testid="private-badge"
  >
    <Icon icon={mdiLock} size="12" aria-hidden />
    {$t('private_mode_badge')}
  </div>
{/if}
