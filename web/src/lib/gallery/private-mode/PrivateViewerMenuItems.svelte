<script lang="ts">
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { setAssetPrivate } from '#lib/gallery/private-mode/mark-private.ts';
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { getSharedLink } from '#lib/utils.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetVisibility, type AssetResponseDto } from '@immich/sdk';
  import { mdiLockOpenVariantOutline, mdiLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The photo menu's "Mark as private", next to "Move to locked folder" so the difference shows, and "Mark as not
  private" on a private photo (only while unlocked, the only time one is in view). The owner's own photos only, and
  only while private mode is on.
  */
  type Props = {
    asset: AssetResponseDto;
  };

  let { asset }: Props = $props();

  // Pages without the top bar (an album, a person) have no lock ring to start it; once is enough, later calls do nothing.
  onMount(() => privateMode.load());

  const isOwner = $derived(authManager.authenticated && authManager.user.id === asset.ownerId);
  const shown = $derived(
    privateMode.showControls &&
      isOwner &&
      !getSharedLink() &&
      !asset.isTrashed &&
      asset.visibility !== AssetVisibility.Locked,
  );
  const isPrivate = $derived(privateMode.isPrivate(asset));
</script>

{#if shown}
  {#if !isPrivate}
    <MenuOption
      text={$t('mark_as_private')}
      subtitle={$t('private_mode_hidden_while_locked')}
      icon={mdiLockOutline}
      onClick={() => setAssetPrivate(asset, toTimelineAsset(asset), true)}
    />
  {:else if privateMode.unlocked}
    <MenuOption
      text={$t('mark_as_not_private')}
      icon={mdiLockOpenVariantOutline}
      onClick={() => setAssetPrivate(asset, toTimelineAsset(asset), false)}
    />
  {/if}
{/if}
