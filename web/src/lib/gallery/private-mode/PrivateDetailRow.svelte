<script lang="ts">
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import type { AssetResponseDto } from '@immich/sdk';
  import { Icon, Text } from '@immich/ui';
  import { mdiLock } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /** The info panel's "Marked private" on the owner's private photo. Rendered by `DetailPanel.svelte`. */
  type Props = {
    asset: AssetResponseDto;
  };

  let { asset }: Props = $props();

  // Pages without the top bar (an album, a person) have no lock ring to start it; once is enough, later calls do nothing.
  onMount(() => privateMode.load());

  const shown = $derived(
    privateMode.available &&
      authManager.authenticated &&
      authManager.user.id === asset.ownerId &&
      privateMode.isPrivate(asset),
  );
</script>

{#if shown}
  <div
    class="mx-4 mt-2 flex items-center gap-3 rounded-2xl bg-primary/10 px-4 py-3 text-primary"
    data-testid="private-detail-row"
  >
    <Icon icon={mdiLock} size="18" aria-hidden />
    <Text size="small" fontWeight="medium">{$t('private_mode_marked_private')}</Text>
  </div>
{/if}
