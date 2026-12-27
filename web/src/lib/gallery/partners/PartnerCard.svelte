<script lang="ts">
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import type { PartnerResponseDto } from '@immich/sdk';
  import { Button, Icon, Text } from '@immich/ui';
  import { mdiCheck } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    user: PartnerResponseDto;
    sharedByMe: boolean;
    sharedWithMe: boolean;
    onShareBack: () => Promise<unknown>;
    onStopSharing: () => Promise<unknown>;
    onShowInTimeline: (inTimeline: boolean) => unknown;
  };

  const { user, sharedByMe, sharedWithMe, onShareBack, onStopSharing, onShowInTimeline }: Props = $props();

  const id = $props.id();
  // Accounts without a name go by their email.
  const name = $derived(user.name || user.email);
  const values = $derived({ partner: name });

  let isBusy = false;

  // Not `disabled` while the request runs: that would drop keyboard focus from the button.
  const handleToggleSharing = async () => {
    if (isBusy) {
      return;
    }

    isBusy = true;
    try {
      await (sharedByMe ? onStopSharing() : onShareBack());
    } finally {
      isBusy = false;
    }
  };
</script>

<div
  role="group"
  aria-labelledby="{id}-name"
  class="mt-6 rounded-2xl border border-gray-200 bg-slate-50 p-5 dark:border-gray-800 dark:bg-gray-900"
>
  <div class="flex items-center gap-4">
    <UserAvatar {user} size="md" />
    <div class="min-w-0 text-start wrap-anywhere">
      <p id="{id}-name" class="text-immich-fg dark:text-immich-dark-fg">{name}</p>
      {#if user.name}
        <p class="text-sm text-immich-fg/75 dark:text-immich-dark-fg/75">{user.email}</p>
      {/if}
    </div>
  </div>

  <hr class="my-4 border border-gray-200 dark:border-gray-700" />

  <div class="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
    <div class="min-w-0 wrap-anywhere text-immich-dark-gray dark:text-gray-200" aria-live="polite">
      <Text size="small" fontWeight="medium">{$t('partner_card_you_share', { values })}</Text>
      {#if sharedByMe}
        <ul class="mt-2 text-sm">
          {#each [$t('partner_can_access_assets'), $t('partner_can_access_location')] as item (item)}
            <li class="flex items-start gap-2 py-1">
              <Icon icon={mdiCheck} class="mt-0.5 shrink-0" aria-hidden />
              {item}
            </li>
          {/each}
        </ul>
      {:else}
        <p class="mt-2 text-sm">{$t('partner_card_you_share_nothing', { values })}</p>
      {/if}
    </div>

    <!-- One button for both states, so keyboard focus stays on it when sharing starts or stops. -->
    <Button
      shape="round"
      size="small"
      color={sharedByMe ? 'secondary' : 'primary'}
      variant={sharedByMe ? 'outline' : 'filled'}
      class="shrink-0 self-start sm:self-center"
      aria-label={sharedByMe ? $t('stop_sharing_photos_with_user') : undefined}
      onclick={handleToggleSharing}
    >
      {sharedByMe ? $t('partner_card_stop_sharing') : $t('partner_card_share_back')}
    </Button>
  </div>

  <hr class="my-4 border border-gray-200 dark:border-gray-700" />

  <div class="wrap-anywhere text-immich-dark-gray dark:text-gray-200">
    <Text size="small" fontWeight="medium">{$t('partner_card_they_share', { values })}</Text>
    <p class="mt-2 text-sm">
      {sharedWithMe ? $t('partner_card_they_share_all', { values }) : $t('partner_card_they_share_nothing', { values })}
    </p>
    {#if sharedWithMe}
      <div class="mt-4">
        <SettingSwitch
          title={$t('show_in_timeline')}
          subtitle={$t('show_in_timeline_setting_description')}
          checked={user.inTimeline ?? false}
          onToggle={onShowInTimeline}
        />
      </div>
    {/if}
  </div>
</div>
