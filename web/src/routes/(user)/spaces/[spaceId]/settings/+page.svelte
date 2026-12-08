<script lang="ts">
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import SpaceDetailsSettings from '#lib/components/spaces/space-details-settings.svelte';
  import SpaceMemberSettings from '#lib/components/spaces/space-member-settings.svelte';
  import SpaceSettingsSection from '#lib/components/spaces/space-settings-section.svelte';
  import SpaceMemberPermissionSettings from '#lib/gallery/components/spaces/space-member-permission-settings.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { SharedSpaceRole, updateSpace, type SharedSpaceUpdateDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';
  import { invalidateAll } from '$app/navigation';
  import type { PageData } from './$types';

  let { data }: { data: PageData } = $props();
  const space = $derived(data.space);
  const member = $derived(data.members.find(({ userId }) => userId === authManager.user.id));
  const isOwner = $derived(member?.role === SharedSpaceRole.Owner);
  const isEditor = $derived(isOwner || member?.role === SharedSpaceRole.Editor);

  // Ahead of the server while the change is in flight; put back when it fails.
  let petsEnabled = $derived(space.petsEnabled ?? false);

  // The Space-wide rules only the owner changes (pets, what editors can do).
  const updateSpaceSettings = async (dto: SharedSpaceUpdateDto, errorMessage: string) => {
    try {
      await updateSpace({ id: space.id, sharedSpaceUpdateDto: dto });
      await invalidateAll();
      return true;
    } catch (error) {
      handleError(error, errorMessage);
      return false;
    }
  };

  const setPetsEnabled = async (value: boolean) => {
    if (!(await updateSpaceSettings({ petsEnabled: value }, $t('spaces_toggle_pets_failed')))) {
      petsEnabled = !value;
    }
  };
</script>

<div class="mx-auto flex w-full max-w-3xl flex-col gap-10 p-4">
  {#if member}
    <!-- Keyed by space: the forms start from this space's values. -->
    {#key space.id}
      {#if isEditor}
        <SpaceSettingsSection
          title={$t('details')}
          description={$t('spaces_details_description')}
          testId="space-settings-details"
        >
          <SpaceDetailsSettings {space} />
        </SpaceSettingsSection>
      {/if}
      {#if isOwner && space.faceRecognitionEnabled && space.hasPets}
        <SpaceSettingsSection title={$t('people')} testId="space-settings-people">
          <SettingSwitch
            title={$t('spaces_show_pets')}
            subtitle={$t('spaces_show_pets_description')}
            bind:checked={petsEnabled}
            onToggle={setPetsEnabled}
          />
        </SpaceSettingsSection>
      {/if}
      {#if isOwner && space.memberManagement}
        <SpaceSettingsSection
          title={$t('spaces_permissions')}
          description={$t('spaces_permissions_description')}
          testId="space-settings-permissions"
        >
          <SpaceMemberPermissionSettings
            {space}
            onChange={async (dto) => {
              await updateSpaceSettings(dto, $t('errors.unable_to_update_space'));
            }}
          />
        </SpaceSettingsSection>
      {/if}
      <SpaceSettingsSection
        title={$t('spaces_your_preferences')}
        description={$t('spaces_your_preferences_description')}
        testId="space-settings-preferences"
      >
        <SpaceMemberSettings {space} {member} />
      </SpaceSettingsSection>
    {/key}
  {/if}
</div>
