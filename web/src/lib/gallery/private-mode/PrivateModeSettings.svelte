<script lang="ts">
  import SettingAccordion from '#lib/components/shared-components/settings/SettingAccordion.svelte';
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import PinCodeCreateForm from '#lib/components/user-settings-page/PinCodeCreateForm.svelte';
  import PrivateModeTurnOffModal from '#lib/gallery/private-mode/PrivateModeTurnOffModal.svelte';
  import PrivateModeUnlockModal from '#lib/gallery/private-mode/PrivateModeUnlockModal.svelte';
  import {
    PRIVATE_MODE_UNLOCK_CHOICES,
    isUnlockChoiceAllowed,
    privateMode,
  } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { PRIVATE_PHOTOS_PATH } from '#lib/gallery/private-mode/private-photos-route.ts';
  import { getAuthStatusQuery } from '#lib/queries/auth.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { Icon, Text, modalManager } from '@immich/ui';
  import { mdiLockOutline, mdiShieldLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  Account settings → Private mode (specs/2026-12-27-private-mode-design.md). On and off, "Unlock for", the count of
  private photos, and how it differs from the Locked Folder. Turning it on needs a PIN, so a user without one creates
  it here first; turning it off needs an unlocked session and no private photo, so the user first picks what happens
  to them. Hidden on a server without private mode. Rendered by `UserSettingsList.svelte`.
  */

  onMount(() => privateMode.load());

  const authStatus = createQuery(getAuthStatusQuery);
  const current = $derived(privateMode.state);
  const hasPinCode = $derived(authStatus.data?.pinCode ?? current?.hasPinCode ?? false);

  let needsPin = $state(false);
  let isBusy = $state(false);
  let checked = $derived(privateMode.enabled || needsPin);

  // The PIN form updates the auth status when it succeeds: carry on turning private mode on.
  $effect(() => {
    if (needsPin && hasPinCode) {
      needsPin = false;
      void turnOn();
    }
  });

  const run = async (action: () => Promise<void>) => {
    isBusy = true;
    try {
      await action();
    } catch (error) {
      handleError(error, $t('private_mode_error_update'));
    } finally {
      isBusy = false;
      checked = privateMode.enabled || needsPin;
    }
  };

  const turnOn = () => run(() => privateMode.update({ enabled: true }));

  const turnOff = async () => {
    if (!privateMode.unlocked && !(await modalManager.show(PrivateModeUnlockModal, {}))) {
      checked = privateMode.enabled;
      return;
    }
    const count = privateMode.state?.privateCount ?? 0;
    if (count > 0) {
      const target = await modalManager.show(PrivateModeTurnOffModal, { count });
      if (!target) {
        checked = privateMode.enabled;
        return;
      }
      await run(async () => {
        await privateMode.release(target);
        await privateMode.update({ enabled: false });
      });
      return;
    }
    await run(() => privateMode.update({ enabled: false }));
  };

  const onToggle = (isChecked: boolean) => {
    if (isChecked && !hasPinCode) {
      needsPin = true;
      return;
    }
    if (!isChecked && needsPin) {
      needsPin = false;
      return;
    }
    void (isChecked ? turnOn() : turnOff());
  };

  const choiceLabel = (minutes: number | null) => {
    if (minutes === null) {
      return $t('private_mode_until_locked');
    }
    return minutes === 60 ? $t('private_mode_one_hour') : $t('private_mode_minutes_short', { values: { minutes } });
  };

  // How long an unlock lasts is part of the lock, so changing it takes the PIN, like turning private mode off.
  const setUnlockMinutes = async (unlockMinutes: number | null) => {
    if (!privateMode.unlocked && !(await modalManager.show(PrivateModeUnlockModal, {}))) {
      return;
    }
    await run(() => privateMode.update({ unlockMinutes }));
  };
</script>

{#if current}
  <SettingAccordion
    icon={mdiShieldLockOutline}
    key="private-mode"
    title={$t('private_mode')}
    subtitle={$t('private_mode_settings_description')}
  >
    <section class="my-4 flex flex-col gap-4 sm:ms-8" data-testid="private-mode-settings">
      <SettingSwitch
        title={$t('private_mode')}
        subtitle={$t('private_mode_enable_description')}
        bind:checked
        disabled={isBusy}
        {onToggle}
      />

      {#if needsPin}
        <div class="flex flex-col gap-2 border-s-2 ps-4" data-testid="private-mode-create-pin">
          <Text size="small">{$t('private_mode_create_pin')}</Text>
          <PinCodeCreateForm showLabel={false} />
        </div>
      {/if}

      {#if privateMode.enabled}
        <div class="flex flex-col gap-4 border-s-2 ps-4">
          <div class="flex flex-col gap-2">
            <Text size="small" fontWeight="medium">{$t('private_mode_unlock_for')}</Text>
            <div class="flex flex-wrap gap-2" role="radiogroup" aria-label={$t('private_mode_unlock_for')}>
              {#each PRIVATE_MODE_UNLOCK_CHOICES as minutes (minutes ?? 'until-locked')}
                {const selected = current.unlockMinutes === minutes}
                {const allowed = isUnlockChoiceAllowed(minutes, current.maxUnlockMinutes)}
                <button
                  type="button"
                  role="radio"
                  aria-checked={selected}
                  disabled={!allowed || isBusy}
                  class={[
                    'rounded-full border px-3 py-1 text-sm',
                    selected ? 'border-primary bg-primary/10 font-medium text-primary' : 'border-gray-300',
                    allowed ? 'cursor-pointer hover:bg-primary/5' : 'cursor-not-allowed opacity-40',
                  ]}
                  onclick={() => setUnlockMinutes(minutes)}
                >
                  {choiceLabel(minutes)}
                </button>
              {/each}
            </div>
            <Text size="tiny" color="muted">{$t('private_mode_unlock_for_description')}</Text>
            {#if current.maxUnlockMinutes !== null}
              <Text size="tiny" color="muted">{$t('private_mode_unlock_capped')}</Text>
            {/if}
          </div>

          <div class="flex items-center gap-2 rounded-full bg-gray-200 px-4 py-2 text-sm dark:bg-gray-700">
            <Icon icon={mdiLockOutline} size="16" aria-hidden />
            <span class="grow" data-testid="private-mode-count">
              {$t('private_mode_marked_count', { values: { count: current.privateCount } })}
            </span>
            {#if current.privateCount > 0}
              <a
                href={PRIVATE_PHOTOS_PATH}
                class="font-medium text-primary hover:underline"
                data-testid="private-mode-show-marked"
              >
                {$t('private_mode_show_marked')}
              </a>
            {/if}
          </div>

          <Text size="tiny" color="muted" class="rounded-xl border px-3 py-2">
            {$t('private_mode_difference')}
            {$t('private_mode_pin_reset_warning')}
          </Text>
        </div>
      {/if}
    </section>
  </SettingAccordion>
{/if}
