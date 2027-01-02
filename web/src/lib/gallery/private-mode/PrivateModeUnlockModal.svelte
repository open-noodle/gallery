<script lang="ts">
  import PinCodeCreateForm from '#lib/components/user-settings-page/PinCodeCreateForm.svelte';
  import { effectiveUnlockMinutes, privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { getAuthStatusQuery } from '#lib/queries/auth.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { isHttpError } from '@immich/sdk';
  import { Button, Icon, Modal, ModalBody, PinInput, Text } from '@immich/ui';
  import { mdiLockOpenVariantOutline, mdiLockOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /**
  The PIN for private mode in a dialog, so the page stays where it is. The Locked Folder's full-page prompt
  (`routes/auth/pin-prompt`) stays as it is; this reuses its PIN input, and its PIN creation form for a user without
  a PIN. Resolves true once unlocked.
  */
  type Props = {
    onClose: (unlocked?: boolean) => void;
  };

  let { onClose }: Props = $props();

  const authStatus = createQuery(getAuthStatusQuery);
  const hasPinCode = $derived(authStatus.data?.pinCode ?? privateMode.state?.hasPinCode ?? true);
  const minutes = $derived(
    effectiveUnlockMinutes(privateMode.state?.unlockMinutes ?? null, privateMode.state?.maxUnlockMinutes ?? null),
  );

  let pinCode = $state('');
  let isBadPinCode = $state(false);
  let isVerified = $state(false);
  let isSubmitting = $state(false);

  const handleUnlock = async (code: string) => {
    if (isSubmitting || isVerified) {
      return;
    }
    isSubmitting = true;
    try {
      await privateMode.unlock(code);
    } catch (error) {
      pinCode = '';
      isSubmitting = false;
      if (isHttpError(error) && error.status === 400) {
        isBadPinCode = true;
        // Also the answer when private mode was turned off or the PIN removed elsewhere: look again.
        void authStatus.refetch();
        await privateMode.refresh();
        if (!privateMode.enabled) {
          onClose();
        }
      } else {
        handleError(error, $t('private_mode_error_update'));
      }
      return;
    }
    isVerified = true;
    onClose(true);
  };
</script>

<Modal
  title={$t('private_mode_show_private_photos')}
  size="small"
  onClose={() => onClose()}
  onOpenAutoFocus={(event) => {
    // `autofocus` counts only while nothing on the page has focus, and the menu that opens this has it: put the cursor
    // in the PIN (or the new PIN) ourselves, a frame later, as the dialog's own focus does, once its content is there.
    event.preventDefault();
    requestAnimationFrame(() =>
      document.querySelector<HTMLElement>('[data-testid="private-mode-unlock"] input')?.focus(),
    );
  }}
>
  <ModalBody>
    <div class="flex flex-col items-center gap-5 pb-2 text-center" data-testid="private-mode-unlock">
      {#if hasPinCode}
        <div class={isBadPinCode ? 'text-danger' : 'text-primary'}>
          <Icon icon={isVerified ? mdiLockOpenVariantOutline : mdiLockOutline} size="48" />
        </div>
        <Text size="small" class="text-pretty">
          {#if minutes === null}
            {$t('private_mode_unlock_prompt_until_locked')}
          {:else}
            {$t('private_mode_unlock_prompt', { values: { minutes } })}
          {/if}
        </Text>
        <PinInput password autofocus bind:value={pinCode} onComplete={handleUnlock} />
        {#if isBadPinCode}
          <Text size="small" color="danger" role="alert">{$t('wrong_pin_code')}</Text>
        {/if}
        <Button shape="round" color="secondary" variant="ghost" onclick={() => onClose()}>{$t('cancel')}</Button>
        <Text size="tiny" color="muted">{$t('private_mode_same_pin')}</Text>
      {:else}
        <Text size="small" class="text-pretty">{$t('private_mode_create_pin')}</Text>
        <PinCodeCreateForm showLabel={false} />
      {/if}
    </div>
  </ModalBody>
</Modal>
