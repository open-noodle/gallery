<script lang="ts">
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import { invalidateSpaces } from '#lib/gallery/spaces/space.query.ts';
  import SpaceHideFromTimelineConfirmModal from '#lib/modals/SpaceHideFromTimelineConfirmModal.svelte';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    getTimelineHidePreview,
    updateMemberPreferences,
    updateMemberTimeline,
    type SharedSpaceMemberResponseDto,
    type SharedSpaceResponseDto,
  } from '@immich/sdk';
  import { Text, modalManager } from '@immich/ui';
  import { t } from 'svelte-i18n';
  import { invalidateAll } from '$app/navigation';

  // The member's own switches for a space (the Settings tab). Each affects only this member.
  interface Props {
    space: SharedSpaceResponseDto;
    member: SharedSpaceMemberResponseDto;
  }

  let { space, member }: Props = $props();

  // Ahead of the server while a change is in flight; put back when it is cancelled or fails.
  const prefs = $state({
    showInTimeline: member.showInTimeline,
    sharePersonMetadata: member.sharePersonMetadata,
    shareFavorites: member.shareFavorites ?? false,
  });

  const setShowInTimeline = async (show: boolean) => {
    try {
      // Only hiding removes photos from my timeline, so only that direction asks first, with the count (#1041 §8).
      if (!show) {
        const { hiddenAssetCount, retainedAssetCount } = await getTimelineHidePreview({ id: space.id });
        const confirmed = await modalManager.show(SpaceHideFromTimelineConfirmModal, {
          spaceName: space.name,
          count: hiddenAssetCount,
          retainedCount: retainedAssetCount,
        });
        if (!confirmed) {
          prefs.showInTimeline = true;
          return;
        }
      }
      await updateMemberTimeline({ id: space.id, sharedSpaceMemberTimelineDto: { showInTimeline: show } });
      // The Photos library view follows the spaces on the timeline (#1038).
      void invalidateSpaces();
      await invalidateAll();
    } catch (error) {
      prefs.showInTimeline = !show;
      handleError(error, $t('errors.unable_to_update_timeline_display_status'));
    }
  };

  const setSharing = async (key: 'sharePersonMetadata' | 'shareFavorites', value: boolean, errorMessage: string) => {
    try {
      await updateMemberPreferences({ id: space.id, sharedSpaceMemberPreferencesDto: { [key]: value } });
      await invalidateAll();
    } catch (error) {
      prefs[key] = !value;
      handleError(error, errorMessage);
    }
  };
</script>

<section class="flex flex-col gap-5" data-testid="space-member-settings">
  <div>
    <Text size="large" fontWeight="medium">{$t('spaces_your_preferences')}</Text>
    <Text size="small" color="muted">{$t('spaces_your_preferences_description')}</Text>
  </div>
  <SettingSwitch
    title={$t('spaces_show_on_timeline')}
    subtitle={$t('spaces_show_on_timeline_description')}
    bind:checked={prefs.showInTimeline}
    onToggle={setShowInTimeline}
  />
  <SettingSwitch
    title={$t('spaces_share_person_metadata')}
    subtitle={$t('spaces_share_person_metadata_description')}
    bind:checked={prefs.sharePersonMetadata}
    onToggle={(value) =>
      setSharing('sharePersonMetadata', value, $t('errors.unable_to_update_person_metadata_sharing'))}
  />
  <SettingSwitch
    title={$t('spaces_share_favorites')}
    subtitle={$t('spaces_share_favorites_description')}
    bind:checked={prefs.shareFavorites}
    onToggle={(value) => setSharing('shareFavorites', value, $t('errors.unable_to_update_favorites_sharing'))}
  />
</section>
