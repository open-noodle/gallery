<script lang="ts">
  import PrivateModeUnlockModal from '#lib/gallery/private-mode/PrivateModeUnlockModal.svelte';
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { Button, Icon, modalManager } from '@immich/ui';
  import { mdiLockOpenVariantOutline, mdiLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The account menu's private-mode entry: "Show private photos" (the PIN in a dialog) while locked, "Hide private
  photos · 14 min" while unlocked. Rendered by `AccountInfoPanel.svelte`; hidden while private mode is off.
  */
  type Props = {
    onClose?: () => void;
  };

  let { onClose }: Props = $props();

  onMount(() => privateMode.load());

  const label = $derived.by(() => {
    if (!privateMode.unlocked) {
      return $t('private_mode_show_private_photos');
    }
    const minutes = privateMode.remainingMinutes;
    return minutes === undefined
      ? $t('private_mode_hide_private_photos')
      : $t('private_mode_hide_private_photos_remaining', { values: { minutes } });
  });

  const handleClick = async () => {
    if (privateMode.unlocked) {
      try {
        await privateMode.lock();
      } catch (error) {
        handleError(error, $t('private_mode_error_update'));
      }
      return;
    }
    onClose?.();
    await modalManager.show(PrivateModeUnlockModal, {});
  };
</script>

{#if privateMode.showControls}
  <Button
    onclick={handleClick}
    size="small"
    color={privateMode.unlocked ? 'primary' : 'secondary'}
    variant={privateMode.unlocked ? 'filled' : 'ghost'}
    shape="round"
    class={privateMode.unlocked
      ? ''
      : 'border hover:bg-immich-primary/10 dark:border-immich-dark-gray dark:bg-gray-500 dark:text-white dark:hover:bg-immich-dark-primary/50'}
    data-testid="private-mode-account-button"
  >
    <div class="flex place-content-center place-items-center gap-2 px-2 text-center">
      <Icon icon={privateMode.unlocked ? mdiLockOpenVariantOutline : mdiLockOutline} size="18" aria-hidden />
      {label}
    </div>
  </Button>
{/if}
