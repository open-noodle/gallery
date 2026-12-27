<!--
  Option M: Gallery does not ship upstream's cluster-groups feature — cross-user recognition is
  answered by shared spaces + face_identity, and ClusterGroupController is deliberately not
  mounted (see server/src/controllers/index.ts). Upstream's cluster-group half of this settings
  page is therefore removed; what remains is the partner sharing that PartnerSettings.svelte used
  to own before #30739 merged the two.
-->
<script lang="ts">
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import { libraryPeopleManager } from '#lib/gallery/library-logins/library-people-manager.svelte.ts';
  import PartnerSelectionModal from '#lib/modals/PartnerSelectionModal.svelte';
  import { createQuery, executeMutation } from '#lib/queries/client.ts';
  import {
    createPartnerMutation,
    getPartnersQuery,
    removePartnerMutation,
    updatePartnerMutation,
  } from '#lib/queries/partner.query.ts';
  import { PartnerDirection, type PartnerResponseDto } from '@immich/sdk';
  import { Button, Icon, IconButton, Text, modalManager } from '@immich/ui';
  import { mdiCheck, mdiClose } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type PartnerSharing = {
    user: PartnerResponseDto;
    sharedByMe: boolean;
    sharedWithMe: boolean;
  };

  const queries = {
    sharedBy: createQuery(() => getPartnersQuery(PartnerDirection.SharedBy)),
    sharedWith: createQuery(() => getPartnersQuery(PartnerDirection.SharedWith)),
  };

  const partners = $derived.by(() => {
    const partners: Record<string, PartnerSharing> = {};
    for (const user of queries.sharedBy.data ?? []) {
      partners[user.id] = { user, sharedByMe: true, sharedWithMe: false };
    }
    for (const user of queries.sharedWith.data ?? []) {
      partners[user.id] = { user, sharedByMe: Object.hasOwn(partners, user.id), sharedWithMe: true };
    }
    return Object.values(partners);
  });

  const handleRemovePartner = (partner: PartnerResponseDto) =>
    executeMutation(removePartnerMutation, [{ id: partner.id }], {
      confirm: {
        title: $t('stop_photo_sharing'),
        prompt: $t('stop_photo_sharing_description', { values: { partner: partner.name } }),
      },
    });

  const handleCreatePartners = async () => {
    const users = await modalManager.show(PartnerSelectionModal, {});

    for (const user of users ?? []) {
      await executeMutation(createPartnerMutation, [{ partnerCreateDto: { sharedWithId: user.id } }]);
    }
  };

  const handleShowOnTimelineChanged = (partner: PartnerSharing, inTimeline: boolean) =>
    executeMutation(updatePartnerMutation, [{ id: partner.user.id, partnerUpdateDto: { inTimeline } }]);
</script>

<section class="my-4">
  <Text size="large" fontWeight="medium">{$t('partners')}</Text>

  {#if partners.length > 0}
    {#each partners as partner (partner.user.id)}
      <div class="mt-6 rounded-2xl border border-gray-200 bg-slate-50 p-5 dark:border-gray-800 dark:bg-gray-900">
        <div class="flex justify-between gap-4 rounded-lg pb-4 transition-all">
          <div class="flex gap-4">
            <UserAvatar user={partner.user} size="md" />
            <div class="text-start">
              <p class="text-immich-fg dark:text-immich-dark-fg">
                {partner.user.name}
              </p>
              <p class="text-sm text-immich-fg/75 dark:text-immich-dark-fg/75">
                {partner.user.email}
              </p>
            </div>
          </div>

          {#if partner.sharedByMe && !libraryPeopleManager.isLogin}
            <IconButton
              shape="round"
              color="secondary"
              variant="ghost"
              onclick={() => handleRemovePartner(partner.user)}
              icon={mdiClose}
              size="small"
              aria-label={$t('stop_sharing_photos_with_user')}
            />
          {/if}
        </div>

        <div class="text-immich-dark-gray dark:text-gray-200">
          <!-- I am sharing my assets with this user -->
          {#if partner.sharedByMe}
            <hr class="my-4 border border-gray-200 dark:border-gray-700" />
            <Text class="my-4" size="small" fontWeight="medium">
              {$t('shared_with_partner', { values: { partner: partner.user.name } })}
            </Text>
            <Text size="tiny" fontWeight="medium">
              {$t('partner_can_access', { values: { partner: partner.user.name } })}
            </Text>
            <ul class="text-sm">
              <li class="mt-2 flex place-items-center gap-2 py-1">
                <Icon icon={mdiCheck} />
                {$t('partner_can_access_assets')}
              </li>
              <li class="flex place-items-center gap-2 py-1">
                <Icon icon={mdiCheck} />
                {$t('partner_can_access_location')}
              </li>
            </ul>
          {/if}

          <!-- this user is sharing assets with me -->
          {#if partner.sharedWithMe}
            <hr class="my-4 border border-gray-200 dark:border-gray-700" />
            <Text class="my-4" size="small" fontWeight="medium">
              {$t('shared_from_partner', { values: { partner: partner.user.name } })}
            </Text>

            <SettingSwitch
              title={$t('show_in_timeline')}
              subtitle={$t('show_in_timeline_setting_description')}
              checked={partner.user.inTimeline ?? false}
              disabled={libraryPeopleManager.isLogin}
              onToggle={(isChecked) => handleShowOnTimelineChanged(partner, isChecked)}
            />
          {/if}
        </div>
      </div>
    {/each}
  {/if}

  {#if libraryPeopleManager.isLogin}
    <Text class="mt-5" size="small" color="muted">{$t('library_login_partners')}</Text>
  {:else}
    <div class="mt-5 flex justify-end">
      <Button shape="round" size="small" onclick={() => handleCreatePartners()}>{$t('add_partner')}</Button>
    </div>
  {/if}
</section>
